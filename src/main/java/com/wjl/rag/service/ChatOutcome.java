package com.wjl.rag.service;

import com.wjl.rag.generate.AnswerResult;
import java.time.LocalDate;

/**
 * 一次问答的对外结果：答案本身 + 「按哪个时点回答的」这层元信息。
 *
 * <p>为什么要把 {@code effectiveAsOf} 单独返回：如果不告诉用户「我是按 2019 年有效的制度答的」，
 * 系统答错年代时用户完全无从判断。时间过滤只有配上时点回显和 notice，才是可审计的。
 *
 * @param effectiveAsOf 本次实际使用的参考日
 * @param timeIntent    参考日来自哪里：EXPLICIT（请求参数）/ RULE（问题文本）/ NONE
 * @param notice        需要提示用户的话（版本词不支持、多年度歧义、历史版本未收录…），无则 null
 */
public record ChatOutcome(AnswerResult answer,
                          LocalDate effectiveAsOf,
                          String timeIntent,
                          String notice) {
}
