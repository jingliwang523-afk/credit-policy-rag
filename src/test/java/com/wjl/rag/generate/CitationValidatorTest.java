package com.wjl.rag.generate;

import static org.assertj.core.api.Assertions.assertThat;

import com.wjl.rag.infra.RagProperties;
import com.wjl.rag.retrieve.RetrievedClause;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CitationValidatorTest {

    private final CitationValidator validator = new CitationValidator(new RagProperties());

    private static RetrievedClause clause(long id, String articleNo, String content) {
        return new RetrievedClause(id, 1L, "商业银行押品管理指引", "银监发〔2017〕16号",
                "第二章 押品范围", articleNo, null, content, false, 0.87);
    }

    private static final RetrievedClause C215 = clause(215, "第三十条",
            "商用房抵押率最高不超过评估价值的百分之六十。\n住宅抵押率最高不超过百分之七十。");

    @Test
    @DisplayName("逐字引文通过校验")
    void acceptsExactQuote() {
        var out = validator.validate(
                List.of(new Citation(215, null, null, null, "商用房抵押率最高不超过评估价值的百分之六十")),
                List.of(C215));

        assertThat(out.ok()).isTrue();
        assertThat(out.citations()).hasSize(1);
        assertThat(out.citations().get(0).articleNo()).isEqualTo("第三十条");
    }

    @Test
    @DisplayName("PDF 折行/空格/全角差异不应误杀——归一后命中即通过")
    void acceptsQuoteWithWhitespaceDifference() {
        var out = validator.validate(
                List.of(new Citation(215, null, null, null, "商用房抵押率\n最高不超过 评估价值的百分之六十")),
                List.of(C215));
        assertThat(out.ok()).isTrue();
    }

    @Test
    @DisplayName("编造的引文被拦住（这是 F5 存在的唯一理由）")
    void rejectsFabricatedQuote() {
        var out = validator.validate(
                List.of(new Citation(215, null, null, null, "商用房抵押率最高不超过评估价值的百分之五十")),
                List.of(C215));

        assertThat(out.ok()).isFalse();
        assertThat(out.citations()).isEmpty();
        assertThat(out.issues()).anySatisfy(i -> assertThat(i).contains("不是原文子串"));
    }

    @Test
    @DisplayName("引用候选集之外的 clause_id 被拦住")
    void rejectsOutOfCandidateClauseId() {
        var out = validator.validate(
                List.of(new Citation(999, null, null, null, "商用房抵押率最高不超过评估价值的百分之六十")),
                List.of(C215));

        assertThat(out.ok()).isFalse();
        assertThat(out.issues()).anySatisfy(i -> assertThat(i).contains("候选集之外"));
    }

    @Test
    @DisplayName("过短引文不算通过：「的」这种两字串必然命中原句，不设下限等于没校验")
    void rejectsTooShortQuote() {
        var out = validator.validate(
                List.of(new Citation(215, null, null, null, "的百分之")),
                List.of(C215));

        assertThat(out.ok()).isFalse();
        assertThat(out.issues()).anySatisfy(i -> assertThat(i).contains("过短"));
    }

    @Test
    @DisplayName("没有引用时视为「无幻觉」，ok=true 但 citations 为空")
    void emptyCitationsAreAcceptable() {
        var out = validator.validate(List.of(), List.of(C215));
        assertThat(out.ok()).isTrue();
        assertThat(out.citations()).isEmpty();
    }
}
