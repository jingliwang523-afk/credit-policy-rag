package com.wjl.rag.infra;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TextNormalizerTest {

    @Test
    @DisplayName("康熙部首会被修回统一汉字：第⼀条 → 第一条")
    void fixesKangxiRadicals() {
        String raw = "第\u2F00条 \u2F8F\u2F00";  // ⼀ / ⾏ 都是康熙部首码点
        assertThat(TextNormalizer.cleanLine(raw)).isEqualTo("第一条 行一");
        // 原文里根本没有 U+4E00 的「一」，说明修复真的发生了
        assertThat(raw).doesNotContain("\u4E00");
    }

    @Test
    @DisplayName("中文标点不被 NFKC 破坏：全角逗号句号原样保留")
    void keepsChinesePunctuation() {
        String raw = "押品包括：住宅，（商用房）。";
        assertThat(TextNormalizer.cleanLine(raw)).isEqualTo(raw);
    }

    @Test
    @DisplayName("compact 让全角百分号与半角等价，用于引文子串判断")
    void compactNormalizesWidth() {
        assertThat(TextNormalizer.compact("不超过 60％"))
                .isEqualTo(TextNormalizer.compact("不超过60%"));
    }

    @Test
    @DisplayName("compact 去掉行内换行与全角空格，避免 PDF 折行误杀引文")
    void compactRemovesWhitespace() {
        assertThat(TextNormalizer.compact("商用房抵押率最高\n不超过\u3000评估价值的百分之六十"))
                .isEqualTo(TextNormalizer.compact("商用房抵押率最高不超过评估价值的百分之六十"));
    }

    @Test
    @DisplayName("joinLines：中文直接相接，英文之间留一个空格")
    void joinLinesConnectsChineseWithoutSpace() {
        assertThat(TextNormalizer.joinLines(List.of("商用房抵押率", "最高不超过百分之六十")))
                .isEqualTo("商用房抵押率最高不超过百分之六十");
        assertThat(TextNormalizer.joinLines(List.of("ratio is", "limited"))).isEqualTo("ratio is limited");
    }

    @Test
    @DisplayName("articleKey / itemKey 归一空白与全角括号")
    void normalizesArticleAndItemKeys() {
        assertThat(TextNormalizer.articleKey(" 第 三十 条 ")).isEqualTo("第三十条");
        assertThat(TextNormalizer.itemKey("(一)")).isEqualTo(TextNormalizer.itemKey("（一）"));
    }
}
