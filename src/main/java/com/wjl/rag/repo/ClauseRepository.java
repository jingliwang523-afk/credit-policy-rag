package com.wjl.rag.repo;

import com.wjl.rag.ingest.ClauseBlock;
import com.wjl.rag.infra.Vectors;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * kb_clause 的读写，全部手写 SQL。
 *
 * <p>幂等策略：{@code ON CONFLICT (doc_id, order_index) DO UPDATE}。
 * 好处是重导入时<b>id 保持不变</b>——评测集里写的 gold_clause_ids 不会因为
 * 重新导入一份文件就全部失效。这条比「先删后插」重要得多，踩过才知道。
 */
@Repository
public class ClauseRepository {

    private static final String UPSERT = """
            INSERT INTO kb_clause (doc_id, chapter, article_no, item_no, order_index,
                                   content, is_table, embedding)
            VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS vector))
            ON CONFLICT (doc_id, order_index) DO UPDATE SET
                chapter    = EXCLUDED.chapter,
                article_no = EXCLUDED.article_no,
                item_no    = EXCLUDED.item_no,
                content    = EXCLUDED.content,
                is_table   = EXCLUDED.is_table,
                embedding  = EXCLUDED.embedding,
                parent_id  = NULL
            RETURNING id
            """;

    private final JdbcTemplate jdbc;

    public ClauseRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 按顺序写入所有条款块，返回「块下标 → 数据库 id」。
     * 子块依赖父块的 id，所以先全量写入，再补 parent_id。
     */
    public long[] upsertAll(long docId, List<ClauseBlock> blocks, List<float[]> vectors) {
        if (blocks.size() != vectors.size()) {
            throw new IllegalStateException("条款数与向量数不一致：" + blocks.size() + " vs " + vectors.size());
        }
        long[] ids = new long[blocks.size()];
        for (int i = 0; i < blocks.size(); i++) {
            ClauseBlock block = blocks.get(i);
            String literal = Vectors.toLiteral(vectors.get(i));
            Long id = jdbc.queryForObject(UPSERT, Long.class,
                    docId,
                    block.chapter(),
                    block.articleNo(),
                    block.itemNo(),
                    i + 1,
                    block.content(),
                    block.table(),
                    literal);
            if (id == null) {
                throw new IllegalStateException("条款写入未返回 id：order_index=" + (i + 1));
            }
            ids[i] = id;
        }
        return ids;
    }

    public void linkParents(long[] ids, List<ClauseBlock> blocks) {
        List<Object[]> batch = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            ClauseBlock block = blocks.get(i);
            if (block.hasParent() && block.parentIdx() < ids.length) {
                batch.add(new Object[]{ids[block.parentIdx()], ids[i]});
            }
        }
        if (!batch.isEmpty()) {
            jdbc.batchUpdate("UPDATE kb_clause SET parent_id = ? WHERE id = ?", batch);
        }
    }

    /** 重导入后块数变少时，清掉尾部残留，避免旧块变成幽灵。 */
    public int deleteFrom(long docId, int orderIndexInclusive) {
        return jdbc.update("DELETE FROM kb_clause WHERE doc_id = ? AND order_index >= ?",
                docId, orderIndexInclusive);
    }

    public int countAll() {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM kb_clause", Integer.class);
        return n == null ? 0 : n;
    }

    public int countByDoc(long docId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM kb_clause WHERE doc_id = ?",
                Integer.class, docId);
        return n == null ? 0 : n;
    }

    /** 评测集 gold 解析用：按「条号 + 文档标题」找条款 id（自然键，重导入不失效）。 */
    public List<Long> findIds(String docTitleLike, String articleNo) {
        StringBuilder sql = new StringBuilder("""
                SELECT c.id FROM kb_clause c JOIN kb_document d ON d.id = c.doc_id
                WHERE 1 = 1
                """);
        List<Object> args = new ArrayList<>();
        if (articleNo != null && !articleNo.isBlank()) {
            sql.append(" AND c.article_no = ?");
            args.add(articleNo.trim());
        }
        if (docTitleLike != null && !docTitleLike.isBlank()) {
            sql.append(" AND d.title LIKE ?");
            args.add("%" + docTitleLike.trim() + "%");
        }
        sql.append(" ORDER BY c.id");
        return jdbc.queryForList(sql.toString(), Long.class, args.toArray());
    }

    public List<Map<String, Object>> listByDoc(long docId) {
        return jdbc.queryForList(
                "SELECT id, order_index, chapter, article_no, item_no, is_table FROM kb_clause "
                        + "WHERE doc_id = ? ORDER BY order_index", docId);
    }
}
