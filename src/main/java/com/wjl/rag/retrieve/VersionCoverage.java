package com.wjl.rag.retrieve;

import java.time.LocalDate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 版本覆盖度检查：知识库在「某个时点」到底有没有可依据的制度。
 *
 * <p>为什么需要它：时间意图识别出来以后，最尴尬的情况是「用户问 2019 年，但库里只有 2024 年版」。
 * 这时候如果照常检索，只会得到一个语义凑合的答案，用户不会知道年份错了。
 * 正确行为是<b>先看覆盖度，没覆盖就明确说没收录</b>——这才是拒答，而不是硬答。
 *
 * <p>只做到「文档级」覆盖：能判断「2019 年有没有任何一份有效制度」，
 * 但判断不了「2019 年有没有关于流动资金贷款的那一份」。后者需要按主题再细分，
 * 本期不做——不过只要库里有任何有效制度，检索层仍然会正常返回 top-K，
 * 模型拿不到相关内容时自己会说「未找到依据」。
 */
@Component
public class VersionCoverage {

    private static final String SQL = """
            SELECT count(*) AS total,
                   count(*) FILTER (
                       WHERE (status IS NULL OR upper(status) = 'EFFECTIVE')
                         AND (effective_from IS NULL OR effective_from <= ?)
                         AND (effective_to IS NULL OR effective_to > ?)
                   ) AS valid,
                   min(effective_from) AS earliest,
                   max(effective_from) AS latest
            FROM kb_document
            """;

    private final JdbcTemplate jdbc;

    public VersionCoverage(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param totalDocs    库里文档总数
     * @param validDocs    该时点有效的文档数
     * @param earliestFrom 全库最早的生效日（用于向用户解释「为什么这个年份查不到」）
     */
    public record Coverage(int totalDocs, int validDocs, LocalDate earliestFrom, LocalDate latestFrom) {

        /** 该时点早于库里最新版本的生效日 → 用户大概率在问已被替代的旧版 */
        public boolean predatesCurrentVersions(LocalDate ref) {
            return latestFrom != null && ref.isBefore(latestFrom);
        }

        public boolean empty() {
            return totalDocs == 0;
        }

        public boolean nothingValid() {
            return totalDocs > 0 && validDocs == 0;
        }
    }

    public Coverage at(LocalDate ref) {
        return jdbc.queryForObject(SQL, (rs, rowNum) -> {
            java.sql.Date earliest = rs.getDate("earliest");
            java.sql.Date latest = rs.getDate("latest");
            return new Coverage(
                    rs.getInt("total"),
                    rs.getInt("valid"),
                    earliest == null ? null : earliest.toLocalDate(),
                    latest == null ? null : latest.toLocalDate());
        }, ref, ref);
    }
}
