package com.wjl.rag.retrieve;

import com.wjl.rag.infra.RagProperties;
import com.wjl.rag.infra.Vectors;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * F3 条款检索：向量（pgvector 余弦）+ BM25 词法，RRF 融合，叠加版本时效过滤。
 *
 * <p>两路为什么要融合：它们错得不一样。
 * <ul>
 *   <li><b>向量</b>抓语义——「借钱要什么材料」能召回「申请材料」；但抓不住精确字串，
 *       问「第三十三条」时它给你一堆语义相近的条款；</li>
 *   <li><b>BM25</b>抓字面——「银监发〔2017〕16号」「抵质押登记」这类词它是精确命中；
 *       但问「能不能用厂房缓释」它只会找含「厂房」的条款。</li>
 * </ul>
 *
 * <p>融合用 <b>RRF（Reciprocal Rank Fusion）</b>而不是分数加权相加：两路分数量纲完全不同
 * （余弦 0~1、BM25 可以到 10+），直接相加等于让 BM25 单方面主导。RRF 只看名次：
 * {@code score = Σ 1/(k + rank)}，k 取 60 是原论文经验值。
 *
 * <p><b>时效过滤必须两路都做</b>：只在 SQL 里加 WHERE 而放任 BM25 召回旧版条款，
 * 融合之后旧条款照样能进 prompt，过滤就成了摆设。所以有效性判定下沉到
 * {@link EffectivePolicy}，向量侧走 SQL 条件、BM25 侧走打分前过滤，口径完全一致。
 *
 * <p>{@code <=>} 是 pgvector 的余弦<b>距离</b>，{@code 1 - 距离} 才是相似度。
 * 用 {@code CAST(? AS vector)} 而不是 {@code ?::vector}：JDBC 的 {@code ?} 后直接跟
 * {@code ::} 在某些驱动版本下会解析出错。
 */
@Component
public class ClauseRetriever {

    private static final Logger log = LoggerFactory.getLogger(ClauseRetriever.class);

    private static final String VECTOR_SQL_HEAD = """
            SELECT c.id, c.doc_id, d.title, d.doc_no, c.chapter, c.article_no, c.item_no,
                   c.content, c.is_table,
                   1 - (c.embedding <=> CAST(? AS vector)) AS score,
                   p.content AS parent_content
            FROM kb_clause c
            JOIN kb_document d ON d.id = c.doc_id
            LEFT JOIN kb_clause p ON p.id = c.parent_id
            WHERE c.embedding IS NOT NULL
            """;

    private static final String EFFECTIVE_WHERE = """
              AND (d.status IS NULL OR upper(d.status) = 'EFFECTIVE')
              AND (d.effective_from IS NULL OR d.effective_from <= ?)
              AND (d.effective_to IS NULL OR d.effective_to > ?)
            """;

    private static final String VECTOR_SQL_TAIL = """
            ORDER BY c.embedding <=> CAST(? AS vector)
            LIMIT ?
            """;

    private final JdbcTemplate jdbc;
    private final Bm25Index bm25;
    private final EffectivePolicy effectivePolicy;
    private final Reranker reranker;
    private final RagProperties props;

    public ClauseRetriever(JdbcTemplate jdbc, Bm25Index bm25, EffectivePolicy effectivePolicy,
                           Reranker reranker, RagProperties props) {
        this.jdbc = jdbc;
        this.bm25 = bm25;
        this.effectivePolicy = effectivePolicy;
        this.reranker = reranker;
        this.props = props;
    }

    public List<RetrievedClause> retrieve(String question, float[] queryVector,
                                          Integer topKOverride, LocalDate asOf) {
        int topK = topKOverride == null ? props.getRetrieve().getTopK() : topKOverride;
        RagProperties.Retrieve.Hybrid hybrid = props.getRetrieve().getHybrid();
        RagProperties.Retrieve.Rerank rerankCfg = props.getRetrieve().getRerank();
        boolean filter = effectivePolicy.enabled();
        LocalDate ref = effectivePolicy.referenceDate(asOf);
        boolean rerankOn = rerankCfg.isEnabled() && reranker.available();

        // 有 rerank 时，RRF 保留 20 条候选给它筛；没有 rerank 时直接取 topK
        int fusionLimit = rerankOn ? rerankCfg.getCandidates() : topK;
        int perPath = hybrid.isEnabled() ? hybrid.getCandidates() : Math.max(topK, fusionLimit);

        List<RetrievedClause> vectorHits = vectorSearch(Vectors.toLiteral(queryVector), perPath, filter, ref);
        List<RetrievedClause> candidates;
        if (hybrid.isEnabled()) {
            List<RetrievedClause> bm25Hits = bm25.search(question, perPath, ref, filter);
            candidates = fuse(vectorHits, bm25Hits, fusionLimit, hybrid.getRrfK());
            log.debug("混合检索（时效过滤={} 参考日={}）：向量={} BM25={} 融合后={}",
                    filter, ref,
                    vectorHits.stream().map(RetrievedClause::id).toList(),
                    bm25Hits.stream().map(RetrievedClause::id).toList(),
                    candidates.stream().map(RetrievedClause::id).toList());
        } else {
            candidates = applyMinScore(vectorHits).stream().limit(fusionLimit).toList();
            log.debug("纯向量检索（时效过滤={} 参考日={}）：{}",
                    filter, ref, candidates.stream().map(RetrievedClause::id).toList());
        }

        if (rerankOn) {
            List<RetrievedClause> reranked = reranker.rerank(question, candidates, topK, rerankCfg.getMinScore());
            log.debug("Rerank 后 top-{}：{}（阈值 {}）", topK,
                    reranked.stream().map(RetrievedClause::id).toList(), rerankCfg.getMinScore());
            return reranked;
        }
        return candidates.stream().limit(topK).toList();
    }

    private List<RetrievedClause> vectorSearch(String literal, int limit, boolean filter, LocalDate ref) {
        String sql = VECTOR_SQL_HEAD + (filter ? EFFECTIVE_WHERE : "") + VECTOR_SQL_TAIL;
        List<Object> args = new ArrayList<>();
        args.add(literal);
        if (filter) {
            args.add(ref);
            args.add(ref);
        }
        args.add(literal);
        args.add(limit);

        return jdbc.query(sql, (rs, rowNum) -> new RetrievedClause(
                rs.getLong("id"),
                rs.getLong("doc_id"),
                rs.getString("title"),
                rs.getString("doc_no"),
                rs.getString("chapter"),
                rs.getString("article_no"),
                rs.getString("item_no"),
                rs.getString("content"),
                rs.getBoolean("is_table"),
                rs.getDouble("score"),
                rs.getString("parent_content")), args.toArray());
    }

    /**
     * RRF 融合：只看名次，不看原始分数。
     * 同一路里名次越靠前贡献越大；两路都命中的条款会被自然地推到前面。
     */
    private List<RetrievedClause> fuse(List<RetrievedClause> vectorHits,
                                       List<RetrievedClause> bm25Hits,
                                       int topK, int rrfK) {
        Map<Long, Double> scores = new LinkedHashMap<>();
        Map<Long, RetrievedClause> byId = new LinkedHashMap<>();

        for (int i = 0; i < vectorHits.size(); i++) {
            RetrievedClause c = vectorHits.get(i);
            byId.putIfAbsent(c.id(), c);
            scores.merge(c.id(), 1.0 / (rrfK + i + 1), Double::sum);
        }
        for (int i = 0; i < bm25Hits.size(); i++) {
            RetrievedClause c = bm25Hits.get(i);
            byId.putIfAbsent(c.id(), c);
            scores.merge(c.id(), 1.0 / (rrfK + i + 1), Double::sum);
        }

        List<Map.Entry<Long, Double>> ranked = new ArrayList<>(scores.entrySet());
        ranked.sort(Map.Entry.<Long, Double>comparingByValue().reversed());
        return ranked.stream()
                .limit(topK)
                .map(e -> withScore(byId.get(e.getKey()), e.getValue()))
                .toList();
    }

    private List<RetrievedClause> applyMinScore(List<RetrievedClause> rows) {
        double minScore = props.getRetrieve().getMinScore();
        if (minScore <= 0) {
            return rows;
        }
        return rows.stream().filter(r -> r.score() >= minScore).toList();
    }

    private static RetrievedClause withScore(RetrievedClause c, double score) {
        return new RetrievedClause(c.id(), c.docId(), c.docTitle(), c.docNo(), c.chapter(),
                c.articleNo(), c.itemNo(), c.content(), c.table(), score, c.parentContent());
    }
}
