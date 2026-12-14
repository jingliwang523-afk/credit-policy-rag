package com.wjl.rag.service;

import com.wjl.rag.generate.AnswerGenerator;
import com.wjl.rag.generate.AnswerResult;
import com.wjl.rag.repo.QaLogRepository;
import com.wjl.rag.retrieve.ClauseRetriever;
import com.wjl.rag.retrieve.RetrievedClause;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Service;

/**
 * 问答主链路：问题向量化 → top-K 检索 → 生成+校验 → 落日志。
 *
 * <p>这条链路完全自持，没有 Advisor 黑盒（技术选型 §2.4）。每一环都能单独测、单独换：
 * 换 embedding 换一个 bean，换检索换一条 SQL，换生成换 prompt。
 */
@Service
public class ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    private final EmbeddingModel embeddingModel;
    private final ClauseRetriever retriever;
    private final AnswerGenerator generator;
    private final QaLogRepository qaLog;
    private final BadcaseRecorder badcases;

    public ChatService(EmbeddingModel embeddingModel,
                       ClauseRetriever retriever,
                       AnswerGenerator generator,
                       QaLogRepository qaLog,
                       BadcaseRecorder badcases) {
        this.embeddingModel = embeddingModel;
        this.retriever = retriever;
        this.generator = generator;
        this.qaLog = qaLog;
        this.badcases = badcases;
    }

    public AnswerResult ask(String question) {
        return ask(question, null, true);
    }

    /**
     * @param writeLog 评测跑批时传 false：qa_log 只记真实用户问答，不把回归题混进去
     */
    public AnswerResult ask(String question, boolean writeLog) {
        return ask(question, null, writeLog);
    }

    /**
     * @param asOf 版本时效的参考日；null = 用配置或今天。用于「某一时点的有效制度」类提问与对照实验
     */
    public AnswerResult ask(String question, LocalDate asOf, boolean writeLog) {
        long started = System.currentTimeMillis();
        float[] queryVector = embeddingModel.embed(question);
        long embedded = System.currentTimeMillis();
        List<RetrievedClause> candidates = retriever.retrieve(question, queryVector, null, asOf);
        long retrieved = System.currentTimeMillis();

        AnswerResult result = generator.generate(question, candidates);
        if (writeLog) {
            qaLog.log(question, result);
        }
        // F5：重试后仍交不出可溯源答案 → 记 badcase，便于按清单调 prompt
        if (result.degraded()) {
            badcases.record(question, result);
        }

        log.info("问答完成：问题=「{}」命中={} 引用={} 降级={} 耗时=embed {}ms/检索 {}ms/生成 {}ms",
                question,
                candidates.stream().map(RetrievedClause::id).toList(),
                result.citations().size(),
                result.degraded(),
                embedded - started, retrieved - embedded, result.latencyMs());
        return result;
    }
}
