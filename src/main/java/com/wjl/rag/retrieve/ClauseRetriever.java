package com.wjl.rag.retrieve;

import com.wjl.rag.infra.RagProperties;
import com.wjl.rag.infra.Vectors;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * F3 条款检索：pgvector 余弦距离 top-K，手写 SQL。
 *
 * <p>为什么不用 {@code PgVectorStore.similaritySearch()}（技术选型 §2.6）：
 * v1.1 要做版本时效过滤和 BM25 混合检索，抽象层两样都挡路；而且这里要
 * 联表拿 doc_title，一行 SQL 比两段代码清楚。
 *
 * <p>{@code <=>} 是 pgvector 的余弦<b>距离</b>，{@code 1 - 距离} 才是相似度——
 * 这个换算面试常问，注释留在这里。{@code CAST(? AS vector)} 而不是
 * {@code ?::vector}：JDBC 的 {@code ?} 后面直接跟 {@code ::} 在某些驱动版本下会解析出错。
 */
@Component
public class ClauseRetriever {

    private static final Logger log = LoggerFactory.getLogger(ClauseRetriever.class);

    private static final String SQL = """
            SELECT c.id,
                   c.doc_id,
                   d.title,
                   d.doc_no,
                   c.chapter,
                   c.article_no,
                   c.item_no,
                   c.content,
                   c.is_table,
                   1 - (c.embedding <=> CAST(? AS vector)) AS score
            FROM kb_clause c
            JOIN kb_document d ON d.id = c.doc_id
            WHERE c.embedding IS NOT NULL
            ORDER BY c.embedding <=> CAST(? AS vector)
            LIMIT ?
            """;

    private final JdbcTemplate jdbc;
    private final RagProperties props;

    public ClauseRetriever(JdbcTemplate jdbc, RagProperties props) {
        this.jdbc = jdbc;
        this.props = props;
    }

    public List<RetrievedClause> retrieve(float[] queryVector, Integer topKOverride) {
        int topK = topKOverride == null ? props.getRetrieve().getTopK() : topKOverride;
        String literal = Vectors.toLiteral(queryVector);

        List<RetrievedClause> rows = jdbc.query(SQL, (rs, rowNum) -> new RetrievedClause(
                rs.getLong("id"),
                rs.getLong("doc_id"),
                rs.getString("title"),
                rs.getString("doc_no"),
                rs.getString("chapter"),
                rs.getString("article_no"),
                rs.getString("item_no"),
                rs.getString("content"),
                rs.getBoolean("is_table"),
                rs.getDouble("score")), literal, literal, topK);

        double minScore = props.getRetrieve().getMinScore();
        if (minScore <= 0) {
            log.debug("检索 top-{}：{}", topK, rows.stream().map(RetrievedClause::id).toList());
            return rows;
        }
        List<RetrievedClause> filtered = new ArrayList<>(rows.size());
        for (RetrievedClause row : rows) {
            if (row.score() >= minScore) {
                filtered.add(row);
            }
        }
        log.debug("检索 top-{} 按 min-score={} 过滤：{}/{}", topK, minScore, filtered.size(), rows.size());
        return filtered;
    }
}
