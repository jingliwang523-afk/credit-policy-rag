package com.wjl.rag.retrieve;

/**
 * 检索命中的条款（F3 输出）。
 *
 * @param score 余弦相似度 = 1 - 余弦距离，取值 [0,1]（pgvector 的 {@code <=>} 给的是距离）
 */
public record RetrievedClause(long id,
                              long docId,
                              String docTitle,
                              String docNo,
                              String chapter,
                              String articleNo,
                              String itemNo,
                              String content,
                              boolean table,
                              double score) {

    public String label() {
        String art = articleNo == null ? "（无条号）" : articleNo;
        return itemNo == null ? art : art + itemNo;
    }
}
