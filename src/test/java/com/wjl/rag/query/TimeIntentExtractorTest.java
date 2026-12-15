package com.wjl.rag.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TimeIntentExtractorTest {

    /** 固定「今天」，否则测试会随日期漂移 */
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 14);
    private final TimeIntentExtractor extractor = new TimeIntentExtractor();

    @Test
    @DisplayName("「2019年」→ 该年 12-31（年末能选中年内最后生效的版本）")
    void absoluteYear() {
        TimeIntent i = extractor.extract("2019年流动资金贷款的期限是怎么规定的？", TODAY);
        assertThat(i.asOf()).isEqualTo(LocalDate.of(2019, 12, 31));
        assertThat(i.source()).isEqualTo(TimeIntent.Source.RULE);
        assertThat(i.evidence()).contains("2019");
    }

    @Test
    @DisplayName("「2019年3月」→ 该月月末")
    void absoluteYearWithMonth() {
        TimeIntent i = extractor.extract("2019年3月的押品折算率规定是什么？", TODAY);
        assertThat(i.asOf()).isEqualTo(LocalDate.of(2019, 3, 31));
    }

    @Test
    @DisplayName("「期限不超过三年」不能被误判成时间意图——这是最容易踩的坑")
    void durationIsNotTimeIntent() {
        TimeIntent i = extractor.extract("流动资金贷款期限原则上不超过三年，最长可以到几年？", TODAY);
        assertThat(i.asOf()).isNull();
        assertThat(i.source()).isEqualTo(TimeIntent.Source.NONE);
    }

    @Test
    @DisplayName("相对时间：去年 / 三年前")
    void relativeYears() {
        assertThat(extractor.extract("去年的押品重估频率要求？", TODAY).asOf())
                .isEqualTo(LocalDate.of(2025, 12, 31));
        assertThat(extractor.extract("三年前的流动资金贷款期限规定？", TODAY).asOf())
                .isEqualTo(LocalDate.of(2023, 12, 31));
    }

    @Test
    @DisplayName("「上一版」是版本意图不是日期：不猜日期，但标记出来让上层提示用户")
    void versionKeywordIsNotDate() {
        TimeIntent i = extractor.extract("上一版的流动资金贷款期限是怎么规定的？", TODAY);
        assertThat(i.asOf()).isNull();
        assertThat(i.versionKeyword()).isTrue();
        assertThat(i.evidence()).contains("上一版");
    }

    @Test
    @DisplayName("出现多个年份要标记歧义，不能装作没看见")
    void multipleYearsAreAmbiguous() {
        TimeIntent i = extractor.extract("2024年相比2019年，流动资金贷款期限有什么变化？", TODAY);
        assertThat(i.ambiguous()).isTrue();
        assertThat(i.evidence()).contains("2024");
    }

    @Test
    @DisplayName("「现行」「当前」→ 今天")
    void currentMeansToday() {
        assertThat(extractor.extract("现行规定下个人消费贷款期限？", TODAY).asOf()).isEqualTo(TODAY);
    }

    @Test
    @DisplayName("中文小数字转换")
    void chineseNumerals() {
        assertThat(TimeIntentExtractor.toNumber("三")).isEqualTo(3);
        assertThat(TimeIntentExtractor.toNumber("十二")).isEqualTo(12);
        assertThat(TimeIntentExtractor.toNumber("二十")).isEqualTo(20);
        assertThat(TimeIntentExtractor.toNumber("二十五")).isEqualTo(25);
        assertThat(TimeIntentExtractor.toNumber("3")).isEqualTo(3);
    }

    @Test
    @DisplayName("「2023年逾期记录」不是时间意图——年份只是被陈述的事实，不能拿来切历史版本")
    void yearInFactualStatementIsNotTimeIntent() {
        TimeIntent i = extractor.extract("2023年逾期记录会影响本次授信额度吗？", TODAY);
        assertThat(i.asOf()).isNull();
        assertThat(i.source()).isEqualTo(TimeIntent.Source.NONE);
    }

    @Test
    @DisplayName("「2022年5月的逾期记录」同样不触发")
    void yearMonthInFactualStatementDoesNotTrigger() {
        TimeIntent i = extractor.extract("客户2022年5月的逾期记录算不算重大不良？", TODAY);
        assertThat(i.asOf()).isNull();
    }

    @Test
    @DisplayName("年份后跟制度语境词仍要触发：2019年施行的办法")
    void yearWithPolicyContextTriggers() {
        TimeIntent i = extractor.extract("2019年施行的流动资金贷款规定是什么？", TODAY);
        assertThat(i.asOf()).isEqualTo(LocalDate.of(2019, 12, 31));
    }

    @Test
    @DisplayName("年份后跟逗号（独立时间状语）要触发")
    void yearWithCommaTriggers() {
        TimeIntent i = extractor.extract("2019年，流动资金贷款期限怎么规定？", TODAY);
        assertThat(i.asOf()).isEqualTo(LocalDate.of(2019, 12, 31));
    }
}
