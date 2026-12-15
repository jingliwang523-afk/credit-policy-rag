package com.wjl.rag.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wjl.rag.generate.AnswerResult;
import com.wjl.rag.generate.Citation;
import com.wjl.rag.generate.CitationValidator;
import com.wjl.rag.infra.RagException;
import com.wjl.rag.infra.RagProperties;
import com.wjl.rag.infra.TextNormalizer;
import com.wjl.rag.repo.ClauseRepository;
import com.wjl.rag.retrieve.RetrievedClause;
import com.wjl.rag.service.ChatService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * F6 评测跑批。
 *
 * <p>三个刻意的设计：
 * <ol>
 *   <li><b>命中判定支持三级 gold</b>：显式 clause_id &gt; 自然键（文名+条号）&gt; 关键词代理。
 *       前两级是严格指标；第三级是「语料/标注还没齐」时的兜底，报告里单独计数，
 *       不许混进严格口径里装作准确。</li>
 *   <li><b>答案正确率自动判定 + 留人工口子</b>：PRD 说人工判定，但每条都靠人眼盯
 *       就没法一键跑。这里先用 must_contain / must_not_contain 自动判，
 *       同时把答案原文写进 report.md 供人工复核——自动判错的不一定是模型错。</li>
 *   <li><b>引用做二次校验</b>：把最终返回的 citations 再喂回 validator 跑一遍。
 *       理论上恒过；不过就是代码 bug。这是给 F5 加的自检，不是走过场。</li>
 * </ol>
 */
@Component
public class EvalRunner {

    private static final Logger log = LoggerFactory.getLogger(EvalRunner.class);

    private final ChatService chatService;
    private final ClauseRepository clauseRepository;
    private final CitationValidator validator;
    private final RagProperties props;
    private final ObjectMapper mapper;

    public EvalRunner(ChatService chatService,
                      ClauseRepository clauseRepository,
                      CitationValidator validator,
                      RagProperties props,
                      ObjectMapper mapper) {
        this.chatService = chatService;
        this.clauseRepository = clauseRepository;
        this.validator = validator;
        this.props = props;
        this.mapper = mapper;
    }

    /** gold 的三种来源，决定 hit 有多可信。 */
    private record Gold(List<Long> ids, Set<String> articles, Set<String> keywords, String mode) {
    }

    public EvalReport run() {
        List<EvalCase> cases = loadCases();
        int clauseCount = clauseRepository.countAll();
        if (clauseCount == 0) {
            throw new RagException("EVAL_EMPTY_KB",
                    "知识库为空，先导入语料再跑评测：curl -X POST localhost:8080/api/documents/import");
        }

        List<CaseResult> results = new ArrayList<>();
        int hitSample = 0;
        int hitCount = 0;
        int keywordProxy = 0;
        int answerable = 0;
        int withCitation = 0;
        int answerOkCount = 0;
        int unanswerable = 0;
        int refusalOk = 0;
        int degradedCount = 0;
        int citationsTotal = 0;
        int citationsFailed = 0;
        List<Long> latencies = new ArrayList<>();
        double totalCost = 0;

        for (EvalCase c : cases) {
            int id = c.id() == null ? results.size() + 1 : c.id();
            String category = c.categoryOrDefault();
            long started = System.currentTimeMillis();

            AnswerResult result;
            try {
                result = chatService.ask(c.question(), c.asOf(), false).answer();
            } catch (RuntimeException e) {
                log.error("用例 {} 执行异常：{}", id, e.getMessage());
                long latency = System.currentTimeMillis() - started;
                latencies.add(latency);
                results.add(new CaseResult(id, c.question(), category, Boolean.FALSE, "NONE",
                        List.of(), List.of(), false, 0, false, true, latency, 0,
                        "", List.of("执行异常：" + e.getMessage())));
                continue;
            }

            long latency = System.currentTimeMillis() - started;
            latencies.add(latency);
            totalCost += result.cost();
            if (result.degraded()) {
                degradedCount++;
            }

            List<RetrievedClause> candidates = result.candidates() == null
                    ? List.of() : result.candidates();
            List<Long> retrievedIds = candidates.stream().map(RetrievedClause::id).toList();

            // F5 自检：把返回的引用重新校验一遍
            CitationValidator.Outcome recheck = validator.validate(result.citations(), candidates);
            citationsTotal += result.citations().size();
            if (!recheck.ok()) {
                citationsFailed += result.citations().size() - recheck.citations().size();
                log.error("用例 {} 的返回引用未通过二次校验：{}", id, recheck.issues());
            }

            Gold gold = resolveGold(c);
            Boolean hit = null;
            String mode = gold == null ? "NONE" : gold.mode();
            if (gold != null) {
                hit = computeHit(gold, c, candidates);
                if (hit != null) {
                    hitSample++;
                    hitCount += hit ? 1 : 0;
                    if ("KEYWORD".equals(mode)) {
                        keywordProxy++;
                    }
                }
            }

            boolean answerOk = c.unanswerable()
                    ? result.citations().isEmpty() && result.answer().contains("未找到")
                    : judgeAnswer(c, result);

            if (c.unanswerable()) {
                unanswerable++;
                refusalOk += answerOk ? 1 : 0;
            } else {
                answerable++;
                withCitation += result.citations().isEmpty() ? 0 : 1;
                answerOkCount += answerOk ? 1 : 0;
            }

            List<String> notes = new ArrayList<>();
            if (gold == null) {
                notes.add("gold 未标注，不计入 Hit@5");
            }
            if (result.degraded()) {
                notes.add("降级：重试后仍无有效引用");
            }
            if (!recheck.ok()) {
                notes.add("引用二次校验失败");
            }

            results.add(new CaseResult(id, c.question(), category, hit, mode,
                    gold == null ? List.of() : gold.ids(),
                    retrievedIds,
                    !result.citations().isEmpty(),
                    result.citations().size(),
                    answerOk,
                    result.degraded(),
                    latency,
                    result.cost(),
                    result.answer(),
                    notes));
        }

        double hitAt5 = hitSample == 0 ? 0 : (double) hitCount / hitSample;
        double answerAccuracy = answerable == 0 ? 0 : (double) answerOkCount / answerable;
        double answerWithCitation = answerable == 0 ? 0 : (double) withCitation / answerable;
        double refusal = unanswerable == 0 ? 0 : (double) refusalOk / unanswerable;
        double citationVerified = citationsTotal == 0 ? 1.0
                : 1.0 - (double) citationsFailed / citationsTotal;
        double degradedRate = cases.isEmpty() ? 0 : (double) degradedCount / cases.size();

        return new EvalReport(
                cases.size(), hitSample, keywordProxy, round(hitAt5),
                round(answerWithCitation), round(citationVerified), round(refusal),
                round(answerAccuracy), round(degradedRate),
                round(avg(latencies)), round(p95(latencies)),
                round(totalCost), round(cases.isEmpty() ? 0 : totalCost / cases.size()),
                clauseCount, props.getRetrieve().getTopK(),
                props.getLlm().getMode(), props.getEmbedding().getMode(),
                props.getLlm().getModel(), props.getEmbedding().getModel(),
                props.getChunk().getMaxChars(),
                props.getRetrieve().getHybrid().isEnabled(),
                props.getRetrieve().getRerank().isEnabled(),
                props.getRetrieve().getEffective().isEnabled(),
                props.getRetrieve().getEffective().getAsOf(),
                results);
    }

    private List<EvalCase> loadCases() {
        Path path = Path.of(props.getEval().getCases());
        if (!Files.isRegularFile(path)) {
            throw new RagException("EVAL_CASES_NOT_FOUND",
                    "评测集不存在：" + path.toAbsolutePath() + "（PRD F6 要求 eval/cases.jsonl）");
        }
        List<EvalCase> cases = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
                if (line.isBlank() || line.trim().startsWith("//")) {
                    continue;
                }
                cases.add(mapper.readValue(line, EvalCase.class));
            }
        } catch (IOException e) {
            throw new RagException("EVAL_CASES_INVALID",
                    "评测集解析失败：" + path + "：" + e.getMessage(), e);
        }
        return cases;
    }

    private Gold resolveGold(EvalCase c) {
        if (c.goldClauseIds() != null && !c.goldClauseIds().isEmpty()) {
            return new Gold(new ArrayList<>(c.goldClauseIds()), Set.of(), Set.of(), "ID");
        }
        Set<String> articles = new LinkedHashSet<>();
        if (c.goldArticles() != null) {
            for (String a : c.goldArticles()) {
                String key = TextNormalizer.articleKey(a);
                if (!key.isEmpty()) {
                    articles.add(key);
                }
            }
        }
        if (!articles.isEmpty()) {
            List<Long> ids = new ArrayList<>();
            for (String a : articles) {
                ids.addAll(clauseRepository.findIds(c.goldDoc(), a));
            }
            return new Gold(ids.stream().distinct().toList(), articles, Set.of(), "NATURAL");
        }
        Set<String> keywords = new LinkedHashSet<>(c.mustContainSafe());
        if (keywords.isEmpty()) {
            return null;
        }
        return new Gold(List.of(), Set.of(), keywords, "KEYWORD");
    }

    private Boolean computeHit(Gold gold, EvalCase c, List<RetrievedClause> candidates) {
        if (candidates.isEmpty()) {
            return Boolean.FALSE;
        }
        for (RetrievedClause candidate : candidates) {
            if (gold.ids().contains(candidate.id())) {
                return Boolean.TRUE;
            }
            if (!gold.articles().isEmpty()) {
                String article = TextNormalizer.articleKey(candidate.articleNo());
                if (gold.articles().contains(article) && docMatches(c.goldDoc(), candidate.docTitle())) {
                    return Boolean.TRUE;
                }
            }
        }
        if (!gold.keywords().isEmpty()) {
            for (RetrievedClause candidate : candidates) {
                String content = TextNormalizer.compact(candidate.content()).toLowerCase(Locale.ROOT);
                boolean all = true;
                for (String keyword : gold.keywords()) {
                    if (!matchesAny(content, keyword)) {
                        all = false;
                        break;
                    }
                }
                if (all) {
                    return Boolean.TRUE;
                }
            }
        }
        return Boolean.FALSE;
    }

    private static boolean docMatches(String goldDoc, String docTitle) {
        if (goldDoc == null || goldDoc.isBlank()) {
            return true;
        }
        String title = TextNormalizer.compact(docTitle);
        return title.contains(TextNormalizer.compact(goldDoc));
    }

    private static boolean judgeAnswer(EvalCase c, AnswerResult result) {
        String answer = TextNormalizer.compact(result.answer()).toLowerCase(Locale.ROOT);
        for (String token : c.mustContainSafe()) {
            if (!matchesAny(answer, token)) {
                return false;
            }
        }
        for (String token : c.mustNotContainSafe()) {
            if (matchesAny(answer, token)) {
                return false;
            }
        }
        // 没写 must_contain 的题：至少要有通过校验的引用，否则视为没答到
        return !c.mustContainSafe().isEmpty() || !result.citations().isEmpty();
    }

    /** 单个 token 支持 {@code a|b} 写多个等价表述（如「60%|百分之六十」）。 */
    private static boolean matchesAny(String normalized, String token) {
        for (String alt : token.split("\\|")) {
            String t = TextNormalizer.compact(alt).toLowerCase(Locale.ROOT);
            if (!t.isEmpty() && normalized.contains(t)) {
                return true;
            }
        }
        return false;
    }

    private static double avg(List<Long> values) {
        return values.isEmpty() ? 0 : values.stream().mapToLong(Long::longValue).average().orElse(0);
    }

    private static double p95(List<Long> values) {
        if (values.isEmpty()) {
            return 0;
        }
        List<Long> sorted = new ArrayList<>(values);
        sorted.sort(Comparator.naturalOrder());
        int index = (int) Math.ceil(sorted.size() * 0.95) - 1;
        return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
    }

    private static double round(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    /** 供报告展示：引用条数合计（含未通过校验的）。 */
    static int citationCount(AnswerResult result) {
        List<Citation> citations = result.citations();
        return citations == null ? 0 : citations.size();
    }
}
