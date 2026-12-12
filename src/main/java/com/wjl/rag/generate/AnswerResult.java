package com.wjl.rag.generate;

import com.wjl.rag.retrieve.RetrievedClause;
import java.util.List;

/**
 * 一次问答的完整结果。
 *
 * @param degraded true 表示 LLM 输出没通过 F5 校验（重试后仍失败），已降级为「未找到依据」
 * @param notes    校验/重试过程中的问题清单，直接写进日志，用于复盘 badcase
 */
public record AnswerResult(String answer,
                           List<Citation> citations,
                           double confidence,
                           List<RetrievedClause> candidates,
                           long latencyMs,
                           int promptTokens,
                           int completionTokens,
                           double cost,
                           int attempts,
                           boolean degraded,
                           List<String> notes) {

    public boolean notFound() {
        return citations == null || citations.isEmpty();
    }
}
