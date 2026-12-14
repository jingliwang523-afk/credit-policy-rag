package com.wjl.rag.query;

import java.time.LocalDate;

/**
 * 从问题里识别出的「时间/版本意图」。
 *
 * @param asOf     建议的参考日（按该时点生效的制度作答）
 * @param source   来源：EXPLICIT（调用方显式传参）/ RULE（从问题文本抽取）/ NONE
 * @param evidence 命中的原文片段，便于日志复盘和向用户解释
 * @param ambiguous 问题里出现多个年份，抽取只取了其中一个
 * @param versionKeyword 问题提到「上一版/旧版/废止前」等版本词（不是日期，本期不处理）
 */
public record TimeIntent(LocalDate asOf, Source source, String evidence,
                         boolean ambiguous, boolean versionKeyword) {

    public enum Source {
        EXPLICIT, RULE, NONE
    }

    public static TimeIntent explicit(LocalDate asOf) {
        return new TimeIntent(asOf, Source.EXPLICIT, "请求参数 as_of", false, false);
    }

    public static TimeIntent none() {
        return new TimeIntent(null, Source.NONE, null, false, false);
    }

    public boolean historical(LocalDate today) {
        return asOf != null && asOf.isBefore(today);
    }
}
