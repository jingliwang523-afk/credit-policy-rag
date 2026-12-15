package com.wjl.rag.retrieve;

/**
 * 检索命中的条款（F3 输出）。
 *
 * @param score 余弦相似度 = 1 - 余弦距离，取值 [0,1]（pgvector 的 {@code <=>} 给的是距离）
 * @param parentContent 父块原文：超长条按「（一）（二）」拆出来的子项，其「有下列情形之一的……」
 *                      这类前提在父块里。只召回子项会把前提丢掉，所以检索时一并回捞。
 *                      无父块时为 null。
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
                              double score,
                              String parentContent) {

    public String label() {
        String art = articleNo == null ? "（无条号）" : articleNo;
        return itemNo == null ? art : art + itemNo;
    }

    public boolean hasParent() {
        return parentContent != null && !parentContent.isBlank();
    }
}
