package com.wjl.rag.retrieve;

import java.util.List;

/**
 * 重排器抽象：对召回候选再打一次相关性分。
 *
 * <p>为什么召回之后还要重排：向量召回和 BM25 都是「粗筛」，它们各自有盲区。
 * Cross-Encoder 把 query 和文档<b>拼在一起</b>过模型，能看到两者的交互，
 * 精度明显高于双塔式的向量相似度；代价是慢——所以只对前面几十条候选做，
 * 不能对全库做。
 *
 * <p>约定：实现必须<b>不抛异常</b>，调用方会把它当「必成功」来用；
 * 不可用（没配 key / 关闭）时 {@link #available()} 返回 false。
 */
public interface Reranker {

    /** 是否可用：开关打开且密钥已配置 */
    boolean available();

    /**
     * @param candidates 已按 RRF 排好序的候选（≤ 配置的 rerank candidates）
     * @param topK       最终要返回几条
     * @param minScore   相关性兜底阈值；低于它的直接丢弃，宁可不答也不带进 prompt
     * @return 重排后的结果；异常时会退回原始顺序的前 topK
     */
    List<RetrievedClause> rerank(String query, List<RetrievedClause> candidates, int topK, double minScore);
}
