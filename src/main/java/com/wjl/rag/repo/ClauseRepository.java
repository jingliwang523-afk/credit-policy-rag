package com.wjl.rag.repo;

import com.wjl.rag.ingest.ClauseBlock;
import com.wjl.rag.infra.Vectors;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.ConnectionCallback;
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

    /**
     * 批量 upsert：一条 SQL 写入整篇文档的全部条款块。
     *
     * <p>以前是逐条 INSERT…RETURNING，一次导入 60 块 = 60 次数据库往返。
     * 现在用 {@code unnest} 把 7 个数组拆成行，一次往返写完；id 另查一次按
     * order_index 取回（ON CONFLICT DO UPDATE 不会改变已有行的 id，所以映射稳定）。
     */
    private static final String UPSERT_BATCH = """
            INSERT INTO kb_clause (doc_id, chapter, article_no, item_no, order_index,
                                   content, is_table, embedding)
            SELECT ?, t.chapter, t.article_no, t.item_no, t.order_index,
                   t.content, t.is_table, t.embedding::vector
            FROM unnest(
                CAST(? AS text[]),
                CAST(? AS text[]),
                CAST(? AS text[]),
                CAST(? AS int[]),
                CAST(? AS text[]),
                CAST(? AS boolean[]),
                CAST(? AS text[])
            ) AS t(chapter, article_no, item_no, order_index, content, is_table, embedding)
            ON CONFLICT (doc_id, order_index) DO UPDATE SET
                chapter    = EXCLUDED.chapter,
                article_no = EXCLUDED.article_no,
                item_no    = EXCLUDED.item_no,
                content    = EXCLUDED.content,
                is_table   = EXCLUDED.is_table,
                embedding  = EXCLUDED.embedding,
                parent_id  = NULL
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
        if (blocks.isEmpty()) {
            return new long[0];
        }
        int n = blocks.size();
        String[] chapters = new String[n];
        String[] articleNos = new String[n];
        String[] itemNos = new String[n];
        Integer[] orderIndexes = new Integer[n];
        String[] contents = new String[n];
        Boolean[] isTables = new Boolean[n];
        String[] embeddingLiterals = new String[n];

        for (int i = 0; i < n; i++) {
            ClauseBlock block = blocks.get(i);
            chapters[i] = block.chapter();
            articleNos[i] = block.articleNo();
            itemNos[i] = block.itemNo();
            orderIndexes[i] = i + 1;
            contents[i] = block.content();
            isTables[i] = block.table();
            embeddingLiterals[i] = Vectors.toLiteral(vectors.get(i));
        }

        jdbc.execute((ConnectionCallback<Void>) conn -> {
            try (PreparedStatement ps = conn.prepareStatement(UPSERT_BATCH)) {
                ps.setLong(1, docId);
                ps.setArray(2, conn.createArrayOf("text", chapters));
                ps.setArray(3, conn.createArrayOf("text", articleNos));
                ps.setArray(4, conn.createArrayOf("text", itemNos));
                ps.setArray(5, conn.createArrayOf("int4", orderIndexes));
                ps.setArray(6, conn.createArrayOf("text", contents));
                ps.setArray(7, conn.createArrayOf("bool", isTables));
                ps.setArray(8, conn.createArrayOf("text", embeddingLiterals));
                ps.executeUpdate();
            }
            return null;
        });

        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM kb_clause WHERE doc_id = ? AND order_index <= ? ORDER BY order_index",
                Long.class, docId, n);
        if (ids.size() != n) {
            throw new IllegalStateException("条款写入后 id 数量不符：" + ids.size() + " vs " + n);
        }
        long[] result = new long[n];
        for (int i = 0; i < n; i++) {
            result[i] = ids.get(i);
        }
        return result;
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
