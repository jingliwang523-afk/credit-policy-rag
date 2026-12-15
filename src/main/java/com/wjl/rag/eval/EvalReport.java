package com.wjl.rag.eval;

import java.util.List;

/**
 * 一次评测的汇总。
 *
 * <p>四个 PRD 要求的指标：{@code hitAt5}、{@code answerAccuracy}、
 * {@code citationVerified}、{@code avgLatencyMs}。其余是解释性字段——
 * 没有分母和参数的指标不能当结论用，所以它们都在一起。
 *
 * @param hitSample       参与 Hit@5 的题数（分母）
 * @param keywordProxyCount 其中用关键词代理 gold 的题数（这些题的 Hit@5 偏乐观）
 * @param citationVerified 重新校验通过率；引用在返回前已强制校验，这个值理论上恒为 100%，
 *                         一旦不为 100% 说明代码有 bug
 * @param degradedRate    被降级为「未找到依据」的比例（F5 重试耗尽的比率）
 */
public record EvalReport(int total,
                         int hitSample,
                         int keywordProxyCount,
                         double hitAt5,
                         double answerWithCitation,
                         double citationVerified,
                         double refusalCorrect,
                         double answerAccuracy,
                         double degradedRate,
                         double avgLatencyMs,
                         double p95LatencyMs,
                         double totalCost,
                         double avgCost,
                         int clauseCount,
                         int topK,
                         String llmMode,
                         String embeddingMode,
                         String llmModel,
                         String embeddingModel,
                         int chunkMaxChars,
                         boolean hybrid,
                         boolean rerank,
                         boolean effectiveFilter,
                         String effectiveAsOf,
                         List<CaseResult> cases) {
}
