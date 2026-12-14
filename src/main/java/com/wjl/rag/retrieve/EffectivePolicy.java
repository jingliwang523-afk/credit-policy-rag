package com.wjl.rag.retrieve;

import com.wjl.rag.infra.RagProperties;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.stereotype.Component;

/**
 * 版本时效策略：判断一份制度在「某个时点」是否有效。
 *
 * <p>为什么这是授信场景的刚需：同名办法常有 2009/2010 版和 2024 版并存，条款表述高度相似
 * （PRD §1.1 列的第一个特点）。不做时效过滤，系统会把<b>已废止条款</b>当依据答出去——
 * 这不是体验问题，是合规事故。PRD 把它放到 v1.1 第一项，现在补上。
 *
 * <p>判定规则（三个条件同时满足才算有效）：
 * <ol>
 *   <li>状态不是废止态（{@code status} 为空视为有效，兼容 PRD §6 的默认值）；</li>
 *   <li>尚未生效期未开始：{@code effective_from == null || effective_from <= 参考日}；</li>
 *   <li>失效日未到：{@code effective_to == null || effective_to > 参考日}。
 *       <b>{@code effective_to} 是「失效时刻」，不含当天</b>——2024 版 2024-07-01 施行，
 *       旧版写 2024-07-01 失效，那么在 7 月 1 日当天只应命中新版。</li>
 * </ol>
 *
 * <p>「参考日」可显式指定（{@code as_of}）：这既是演示手段（问「2019 年当时的规定是什么」），
 * 也是做对照实验的手段（把参考日调到旧版有效期内，看系统会不会答出旧条款）。
 */
@Component
public class EffectivePolicy {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final RagProperties props;

    public EffectivePolicy(RagProperties props) {
        this.props = props;
    }

    public boolean enabled() {
        return props.getRetrieve().getEffective().isEnabled();
    }

    /** 参考日：请求显式指定 > 配置 as-of > 今天（Asia/Shanghai）。 */
    public LocalDate referenceDate(LocalDate override) {
        if (override != null) {
            return override;
        }
        String configured = props.getRetrieve().getEffective().getAsOf();
        if (configured != null && !configured.isBlank()) {
            try {
                return LocalDate.parse(configured.trim());
            } catch (RuntimeException e) {
                // 配置写错不该让问答挂掉，退回今天并告警
                org.slf4j.LoggerFactory.getLogger(EffectivePolicy.class)
                        .warn("rag.retrieve.effective.as-of 格式不合法（{}），已按今天处理", configured);
            }
        }
        return LocalDate.now(ZONE);
    }

    /** 单份文档在参考日是否有效。 */
    public boolean isValid(LocalDate effectiveFrom, LocalDate effectiveTo, String status, LocalDate ref) {
        if (!enabled()) {
            return true;
        }
        if (status != null && !status.isBlank()) {
            String normalized = status.trim().toUpperCase(java.util.Locale.ROOT);
            if (!"EFFECTIVE".equals(normalized)) {
                return false;
            }
        }
        if (effectiveFrom != null && effectiveFrom.isAfter(ref)) {
            return false;
        }
        return effectiveTo == null || effectiveTo.isAfter(ref);
    }
}
