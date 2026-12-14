package com.wjl.rag.retrieve;

import static org.assertj.core.api.Assertions.assertThat;

import com.wjl.rag.infra.RagProperties;
import java.time.LocalDate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class EffectivePolicyTest {

    private static EffectivePolicy policy(boolean enabled, String asOf) {
        RagProperties props = new RagProperties();
        props.getRetrieve().getEffective().setEnabled(enabled);
        props.getRetrieve().getEffective().setAsOf(asOf);
        return new EffectivePolicy(props);
    }

    private static final LocalDate V2024_START = LocalDate.of(2024, 7, 1);

    @Test
    @DisplayName("新规施行前一天：尚未生效，不应被召回")
    void excludesNotYetEffective() {
        EffectivePolicy p = policy(true, null);
        assertThat(p.isValid(V2024_START, null, "EFFECTIVE", LocalDate.of(2024, 6, 30))).isFalse();
    }

    @Test
    @DisplayName("施行当天：已经生效（from 是闭区间）")
    void includesOnEffectiveDay() {
        EffectivePolicy p = policy(true, null);
        assertThat(p.isValid(V2024_START, null, "EFFECTIVE", V2024_START)).isTrue();
    }

    @Test
    @DisplayName("旧规失效日当天：不再有效（to 是开区间），避免新旧同一天同时命中")
    void excludesOnInvalidDay() {
        EffectivePolicy p = policy(true, null);
        assertThat(p.isValid(LocalDate.of(2010, 1, 1), V2024_START, "EFFECTIVE", LocalDate.of(2024, 6, 30)))
                .isTrue();
        assertThat(p.isValid(LocalDate.of(2010, 1, 1), V2024_START, "EFFECTIVE", V2024_START))
                .isFalse();
    }

    @Test
    @DisplayName("status 非 EFFECTIVE 直接排除（显式废止优先于日期）")
    void excludesDeprecatedStatus() {
        EffectivePolicy p = policy(true, null);
        assertThat(p.isValid(null, null, "DEPRECATED", LocalDate.now())).isFalse();
        assertThat(p.isValid(null, null, "ABOLISHED", LocalDate.now())).isFalse();
    }

    @Test
    @DisplayName("关掉过滤后一律视为有效（对照实验用）")
    void disabledReturnsAllTrue() {
        EffectivePolicy p = policy(false, null);
        assertThat(p.isValid(V2024_START, null, "DEPRECATED", LocalDate.of(2000, 1, 1))).isTrue();
    }

    @Test
    @DisplayName("as-of 优先级：请求显式指定 > 配置 > 今天")
    void referenceDatePrecedence() {
        EffectivePolicy withConfig = policy(true, "2019-05-01");
        assertThat(withConfig.referenceDate(null)).isEqualTo(LocalDate.of(2019, 5, 1));
        assertThat(withConfig.referenceDate(LocalDate.of(2024, 8, 1)))
                .isEqualTo(LocalDate.of(2024, 8, 1));
    }
}
