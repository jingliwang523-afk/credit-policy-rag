package com.wjl.rag.generate;

import static org.assertj.core.api.Assertions.assertThat;

import com.wjl.rag.infra.RagProperties;
import com.wjl.rag.retrieve.RetrievedClause;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PromptBuilderTest {

    private final PromptBuilder builder = new PromptBuilder(new RagProperties());

    private static RetrievedClause clause(String content, String parentContent) {
        return new RetrievedClause(214, 1L, "流动资金贷款管理办法", "令2024年第2号",
                "第一章", "第五十一条", "（一）", content, false, 0.9, parentContent);
    }

    @Test
    @DisplayName("子项命中时，父块的前提要进 prompt——否则「有下列情形之一的」这类上下文会丢")
    void includesParentContext() {
        PromptParts parts = builder.build("什么情况下可以这样估算？",
                List.of(clause("（一）各银行业金融机构应根据实际情况……",
                        "有下列情形之一的，可以采用简化测算：")), null);

        assertThat(parts.user()).contains("【所属条前提】");
        assertThat(parts.user()).contains("有下列情形之一的，可以采用简化测算：");
        assertThat(parts.user()).contains("【本项】");
    }

    @Test
    @DisplayName("没有父块时不要凭空造上下文")
    void noParentNoContextLabel() {
        PromptParts parts = builder.build("问题", List.of(clause("普通条款正文", null)), null);
        assertThat(parts.user()).doesNotContain("【所属条前提】");
    }

    @Test
    @DisplayName("父块内容也要计入字符预算，不能超了 max-context-chars")
    void parentCountsTowardBudget() {
        RagProperties props = new RagProperties();
        props.getPrompt().setMaxContextChars(50);
        PromptBuilder small = new PromptBuilder(props);

        RetrievedClause big = clause("甲".repeat(40), "乙".repeat(60));
        PromptParts parts = small.build("问题", List.of(big), null);

        // 第一条总会塞（保证不空），但预算计算必须把父块算进去
        assertThat(parts.used()).hasSize(1);
        assertThat(parts.user().length()).isGreaterThan(100);
    }
}
