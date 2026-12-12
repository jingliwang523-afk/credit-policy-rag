package com.wjl.rag.eval;

import java.util.List;

/**
 * 单题结果。
 *
 * @param hit          Hit@5；{@code null} 表示本题 gold 未能解析、不参与统计
 * @param goldMode     gold 的来源：ID / NATURAL / KEYWORD（说明这个 hit 有多可信）
 * @param answerOk     自动判定的答案正确性（关键词规则，最终仍需人工复核）
 */
public record CaseResult(int id,
                         String question,
                         String category,
                         Boolean hit,
                         String goldMode,
                         List<Long> goldIds,
                         List<Long> retrievedIds,
                         boolean citationOk,
                         int citationCount,
                         boolean answerOk,
                         boolean degraded,
                         long latencyMs,
                         double cost,
                         String answer,
                         List<String> notes) {
}
