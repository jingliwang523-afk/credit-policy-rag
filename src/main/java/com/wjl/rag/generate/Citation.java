package com.wjl.rag.generate;

/**
 * 对外输出的引用（F4 输出结构里的 citations 元素）。
 *
 * <p>{@code quote} 一定是<b>校验通过</b>的原文片段：要么逐字命中，要么归一后命中。
 * 校验不通过的引用不会出现在这个字段里——这是「可溯源」的兑现方式。
 */
public record Citation(long clauseId,
                       String docTitle,
                       String articleNo,
                       String itemNo,
                       String quote) {
}
