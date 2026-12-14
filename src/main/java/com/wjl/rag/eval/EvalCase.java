package com.wjl.rag.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.LocalDate;
import java.util.List;

/**
 * 一条评测用例（PRD F6 格式 + 两个扩展字段）。
 *
 * <p>相比 PRD 的用例格式，多了两样，都是为了「语料还没到位时也能跑」：
 * <ul>
 *   <li>{@code gold_articles} / {@code gold_doc}：用<b>自然键</b>（文名 + 条号）而不是自增 id。
 *       自增 id 会在重新导入后漂移，写死 id 的评测集一改切分规则就全废；</li>
 *   <li>{@code must_contain} 支持用 {@code |} 写多个等价说法，
 *       例如 {@code "60%|百分之六十"}——NFKC 能把全角百分号归一，
 *       但归不了「百分之六十」和「60%」这种同义不同形。</li>
 * </ul>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EvalCase(Integer id,
                       String question,
                       String category,
                       List<Long> goldClauseIds,
                       List<String> goldArticles,
                       String goldDoc,
                       String goldAnswer,
                       List<String> mustContain,
                       List<String> mustNotContain,
                       LocalDate asOf,
                       String note) {

    public String categoryOrDefault() {
        return category == null ? "SINGLE" : category.toUpperCase();
    }

    public boolean unanswerable() {
        return "UNANSWERABLE".equals(categoryOrDefault());
    }

    /** 版本时效类用例：期望答案是「新版条款」，而不是被废止的旧版 */
    public boolean versionTrap() {
        return "VERSION_TRAP".equals(categoryOrDefault());
    }

    public List<String> mustContainSafe() {
        return mustContain == null ? List.of() : mustContain;
    }

    public List<String> mustNotContainSafe() {
        return mustNotContain == null ? List.of() : mustNotContain;
    }
}
