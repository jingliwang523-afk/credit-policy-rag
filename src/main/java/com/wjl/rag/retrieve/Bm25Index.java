package com.wjl.rag.retrieve;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 内存 BM25 索引（v1.1 混合检索的第一路）。
 *
 * <p>为什么值得做：纯向量对<b>专有名词和文号</b>不敏感——问「第三十三条怎么规定的」
 * 或「银监发〔2017〕16号」，向量抓住的是语义，不是那个精确的字串。BM25 正好补这一块，
 * 这正是 PRD §12 写「证明专有名词/文号的召回提升」的由来。
 *
 * <p>实现取舍：语料 200 条量级，直接内存建词频表、查询时全量打分（毫秒级）。
 * 不引 PostgreSQL 扩展（中文要 zhparser/pg_jieba）、不引 Lucene，整个类一百来行，
 * 每一行都能在面试里讲清楚。
 *
 * <p>参数用业界默认 k1=1.2、b=0.75：
 * <ul>
 *   <li>k1 控制词频饱和——同一个词出现 10 次不该比出现 2 次强 5 倍；</li>
 *   <li>b 控制长度归一——长条款天然更容易命中，要惩罚。</li>
 * </ul>
 *
 * <p>索引的不可变性：{@link #rebuild()} 在本地构造完整索引后一次性替换引用，
 * 检索线程要么看到旧索引、要么看到新索引，不会看到半个。导入后调用 rebuild 即可。
 */
@Component
public class Bm25Index {

    private static final Logger log = LoggerFactory.getLogger(Bm25Index.class);
    private static final double K1 = 1.2;
    private static final double B = 0.75;

    private static final String SQL = """
            SELECT c.id, c.doc_id, d.title, d.doc_no, c.chapter, c.article_no, c.item_no,
                   c.content, c.is_table
            FROM kb_clause c
            JOIN kb_document d ON d.id = c.doc_id
            """;

    private final JdbcTemplate jdbc;

    private volatile Index index;

    public Bm25Index(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 导入后调用；否则首次检索时懒加载。 */
    public synchronized void rebuild() {
        List<RetrievedClause> clauses = jdbc.query(SQL, (rs, rowNum) -> new RetrievedClause(
                rs.getLong("id"), rs.getLong("doc_id"), rs.getString("title"),
                rs.getString("doc_no"), rs.getString("chapter"), rs.getString("article_no"),
                rs.getString("item_no"), rs.getString("content"), rs.getBoolean("is_table"), 0.0));

        Map<Long, Map<String, Integer>> tokens = new HashMap<>(clauses.size() * 2);
        Map<Long, Integer> lengths = new HashMap<>(clauses.size() * 2);
        Map<String, Integer> df = new HashMap<>();

        for (RetrievedClause clause : clauses) {
            // 索引文本带上章和条号：问「第三十三条」时能直接命中
            String indexText = (clause.chapter() == null ? "" : clause.chapter() + " ")
                    + (clause.articleNo() == null ? "" : clause.articleNo() + " ")
                    + (clause.content() == null ? "" : clause.content());
            List<String> terms = Bm25Tokenizer.tokenize(indexText);
            Map<String, Integer> tf = new HashMap<>();
            for (String term : terms) {
                tf.merge(term, 1, Integer::sum);
            }
            tokens.put(clause.id(), tf);
            lengths.put(clause.id(), terms.size());
            for (String term : tf.keySet()) {
                df.merge(term, 1, Integer::sum);
            }
        }

        double avgLen = lengths.values().stream().mapToInt(Integer::intValue).average().orElse(1.0);
        index = new Index(clauses, tokens, lengths, df, avgLen);
        log.info("BM25 索引重建完成：{} 条文档，{} 个词元，平均长度 {}",
                clauses.size(), df.size(), String.format(Locale.ROOT, "%.1f", avgLen));
    }

    /** BM25 打分，返回前 n 条（score 为 BM25 分数，不是余弦相似度）。 */
    public List<RetrievedClause> search(String query, int n) {
        Index idx = ensureIndex();
        if (idx.clauses().isEmpty() || query == null || query.isBlank()) {
            return List.of();
        }
        List<String> queryTerms = Bm25Tokenizer.tokenize(query);
        if (queryTerms.isEmpty()) {
            return List.of();
        }

        int total = idx.clauses().size();
        Map<String, Double> idfCache = new HashMap<>();
        List<Scored> scored = new ArrayList<>();

        for (RetrievedClause clause : idx.clauses()) {
            Map<String, Integer> tf = idx.tokens().get(clause.id());
            if (tf == null) {
                continue;
            }
            int len = idx.lengths().getOrDefault(clause.id(), 0);
            double score = 0;
            for (String term : queryTerms) {
                Integer freq = tf.get(term);
                if (freq == null) {
                    continue;
                }
                double idf = idfCache.computeIfAbsent(term, t -> {
                    int docFreq = idx.df().getOrDefault(t, 0);
                    // Lucene 式 IDF，恒为正：ln(1 + (N - df + 0.5)/(df + 0.5))
                    return Math.log(1.0 + (total - docFreq + 0.5) / (docFreq + 0.5));
                });
                double norm = freq + K1 * (1 - B + B * len / idx.avgLen());
                score += idf * (freq * (K1 + 1)) / norm;
            }
            if (score > 0) {
                scored.add(new Scored(clause, score));
            }
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed());
        return scored.stream().limit(n).map(s -> withScore(s.clause(), s.score())).toList();
    }

    private Index ensureIndex() {
        Index idx = index;
        if (idx != null) {
            return idx;
        }
        synchronized (this) {
            if (index == null) {
                rebuild();
            }
            return index;
        }
    }

    private static RetrievedClause withScore(RetrievedClause c, double score) {
        return new RetrievedClause(c.id(), c.docId(), c.docTitle(), c.docNo(), c.chapter(),
                c.articleNo(), c.itemNo(), c.content(), c.table(), score);
    }

    private record Scored(RetrievedClause clause, double score) {
    }

    private record Index(List<RetrievedClause> clauses,
                         Map<Long, Map<String, Integer>> tokens,
                         Map<Long, Integer> lengths,
                         Map<String, Integer> df,
                         double avgLen) {
    }
}
