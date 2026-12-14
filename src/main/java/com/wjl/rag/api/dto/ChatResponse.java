package com.wjl.rag.api.dto;

import com.wjl.rag.generate.Citation;
import java.time.LocalDate;
import java.util.List;

/**
 * PRD §7.2 的响应体。字段名由全局 SNAKE_CASE 策略转成 snake_case。
 *
 * <p>{@code retrievedIds} 和 {@code degraded} 是我额外加的：排查「为什么答成这样」时，
 * 能一眼看出是没召回（retrieved 里没有对的条）还是模型没答好，比翻日志快。
 */
public record ChatResponse(String answer,
                           List<Citation> citations,
                           long latencyMs,
                           double confidence,
                           boolean degraded,
                           List<Long> retrievedIds,
                           double cost,
                           int promptTokens,
                           int completionTokens,
                           LocalDate effectiveAsOf,
                           String timeIntent,
                           String notice) {
}
