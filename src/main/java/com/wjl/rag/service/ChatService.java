package com.wjl.rag.service;

import com.wjl.rag.generate.AnswerGenerator;
import com.wjl.rag.generate.AnswerResult;
import com.wjl.rag.infra.RagException;
import com.wjl.rag.query.TimeIntent;
import com.wjl.rag.query.TimeIntentExtractor;
import com.wjl.rag.repo.QaLogRepository;
import com.wjl.rag.retrieve.ClauseRetriever;
import com.wjl.rag.retrieve.EffectivePolicy;
import com.wjl.rag.retrieve.RetrievedClause;
import com.wjl.rag.retrieve.VersionCoverage;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Service;

/**
 * 问答主链路：时间意图 → 覆盖度检查 → 向量化 → 检索 → 生成+校验 → 落日志。
 *
 * <p>相比最初的版本，这里多了两个前置判断，都是为了「不要自信地答错年代」：
 * <ol>
 *   <li><b>时间意图</b>：问题里写了「2019年」，就按 2019 年有效的制度答，而不是按今天。
 *       这也是为什么 {@code as_of} 不是唯一入口——用户不会传参数，只会打字。</li>
 *   <li><b>覆盖度</b>：如果那个时点库里根本没有有效制度，<b>不做检索也不调模型</b>，
 *       直接明确告知「未收录」。省一次 LLM 调用是小事，不误导用户是大事。</li>
 * </ol>
 *
 * <p>链路完全自持，没有 Advisor 黑盒（技术选型 §2.4）。每一环都能单独测、单独换。
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final EmbeddingModel embeddingModel;
    private final ClauseRetriever retriever;
    private final AnswerGenerator generator;
    private final QaLogRepository qaLog;
    private final BadcaseRecorder badcases;
    private final EffectivePolicy effectivePolicy;
    private final TimeIntentExtractor timeIntentExtractor;
    private final VersionCoverage versionCoverage;

    public ChatService(EmbeddingModel embeddingModel,
                       ClauseRetriever retriever,
                       AnswerGenerator generator,
                       QaLogRepository qaLog,
                       BadcaseRecorder badcases,
                       EffectivePolicy effectivePolicy,
                       TimeIntentExtractor timeIntentExtractor,
                       VersionCoverage versionCoverage) {
        this.embeddingModel = embeddingModel;
        this.retriever = retriever;
        this.generator = generator;
        this.qaLog = qaLog;
        this.badcases = badcases;
        this.effectivePolicy = effectivePolicy;
        this.timeIntentExtractor = timeIntentExtractor;
        this.versionCoverage = versionCoverage;
    }

    public ChatOutcome ask(String question) {
        return ask(question, null, true);
    }

    public ChatOutcome ask(String question, boolean writeLog) {
        return ask(question, null, writeLog);
    }

    /**
     * @param asOf     显式参考日，优先级最高；null 表示交给问题文本抽取
     * @param writeLog 评测跑批时传 false：qa_log 只记真实用户问答
     */
    public ChatOutcome ask(String question, LocalDate asOf, boolean writeLog) {
        LocalDate today = timeIntentExtractor.today();
        TimeIntent intent = asOf != null
                ? TimeIntent.explicit(asOf)
                : timeIntentExtractor.extract(question, today);

        LocalDate ref = effectivePolicy.referenceDate(intent.asOf());
        boolean historical = effectivePolicy.enabled() && ref.isBefore(today);
        StringBuilder notice = new StringBuilder();

        if (intent.versionKeyword() && intent.asOf() == null) {
            notice.append("问题里提到「").append(intent.evidence())
                    .append("」这类版本表述，当前只支持按年份提问（如“2019年”），未按版本作答。");
        }
        if (intent.ambiguous()) {
            append(notice, "问题中出现多个年份，已按 " + ref + " 时点作答。");
        }

        // 历史时点：先看库里有没有那个年代的有效制度，没有就直接拒答，不调模型
        if (historical) {
            VersionCoverage.Coverage coverage = versionCoverage.at(ref);
            if (coverage.empty()) {
                throw new RagException("KB_EMPTY",
                        "知识库为空，请先导入语料：POST /api/documents/import");
            }
            if (coverage.nothingValid()) {
                String reason = coverage.earliestFrom() == null
                        ? "现有制度的生效日期尚未维护"
                        : "现有制度最早自 " + coverage.earliestFrom() + " 起生效";
                String answer = "知识库未收录 " + ref + " 时点有效的制度（" + reason
                        + "），无法按该时点回答。可以去掉时间限定，按现行制度提问。";
                log.info("拒绝回答：参考日 {} 无有效制度（{}）", ref, reason);
                return new ChatOutcome(
                        new AnswerResult(answer, List.of(), 0.0, List.of(), 0, 0, 0, 0.0,
                                0, false, List.of("history_not_covered")),
                        ref, intent.source().name(), notice.toString());
            }
        }

        long started = System.currentTimeMillis();
        float[] queryVector = embeddingModel.embed(question);
        long embedded = System.currentTimeMillis();
        List<RetrievedClause> candidates = retriever.retrieve(question, queryVector, null, ref);
        long retrieved = System.currentTimeMillis();

        AnswerResult result = generator.generate(question, candidates, ref);

        // 历史时点 + 没找到依据：大概率是那年的版本本来就没收录，要把这句话说清楚
        if (historical && result.notFound()) {
            VersionCoverage.Coverage coverage = versionCoverage.at(ref);
            if (coverage.predatesCurrentVersions(ref)) {
                // 参考日早于库里最新版本的生效日：用户问的大概率是被替代的旧版，而旧版没入库
                append(notice, "该时点早于现行版本的生效日（" + coverage.latestFrom()
                        + "），当时有效的旧版制度未收录，所以无法作答。");
            } else {
                append(notice, "已按 " + ref + " 时点检索，未找到可依据条款。");
            }
        }

        if (writeLog) {
            qaLog.log(question, result);
        }
        if (result.degraded()) {
            badcases.record(question, result);
        }

        log.info("问答完成：问题=「{}」参考日={}（{}）命中={} 引用={} 降级={} 耗时=embed {}ms/检索 {}ms/生成 {}ms",
                question, ref, intent.source(),
                candidates.stream().map(RetrievedClause::id).toList(),
                result.citations().size(),
                result.degraded(),
                embedded - started, retrieved - embedded, result.latencyMs());

        return new ChatOutcome(result, ref, intent.source().name(), notice.toString());
    }

    private static void append(StringBuilder sb, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(' ');
        }
        sb.append(text);
    }
}
