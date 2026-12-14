package com.wjl.rag.api.dto;

import jakarta.validation.constraints.NotBlank;
import java.time.LocalDate;

/**
 * @param asOf 可选：按「某一时点」的制度版本作答（yyyy-MM-dd）。不传 = 今天。
 *             这是版本时效过滤的对外开关，也方便演示「2019 年当时是怎么规定的」。
 */
public record ChatRequest(@NotBlank(message = "question 不能为空") String question,
                          LocalDate asOf) {
}
