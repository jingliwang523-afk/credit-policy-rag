package com.wjl.rag.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ClauseSplitterTest {

    private final ClauseSplitter splitter = new ClauseSplitter();

    private static List<RawLine> lines(String... texts) {
        List<RawLine> list = new ArrayList<>();
        float y = 20;
        for (String text : texts) {
            list.add(RawLine.of(1, y, text));
            y += 20;
        }
        return list;
    }

    @Test
    @DisplayName("按「第X条」切成条，章标题归到所属条，条文之前的封面不入库")
    void splitsByArticleAndKeepsChapter() {
        List<ClauseBlock> blocks = splitter.split(lines(
                "商业银行押品管理指引",
                "银监发〔2017〕16号",
                "第一章 总则",
                "第一条 为规范商业银行押品管理，制定本指引。",
                "第二条 本指引所称押品，是指债务人或第三人提供的用于担保债权的财产。",
                "第二章 押品范围",
                "第三条 下列财产可以用于担保：",
                "（一）住宅；",
                "（二）商用房。",
                "第四条 商用房抵押率最高不超过评估价值的百分之六十。"), 600, 4);

        // 封面两行 + 发文号被丢弃，只剩 4 条
        assertThat(blocks).hasSize(4);
        assertThat(blocks).extracting(ClauseBlock::articleNo)
                .containsExactly("第一条", "第二条", "第三条", "第四条");
        assertThat(blocks.get(0).chapter()).isEqualTo("第一章 总则");
        assertThat(blocks.get(2).chapter()).isEqualTo("第二章 押品范围");
        assertThat(blocks.get(2).content()).contains("（一）住宅", "（二）商用房");
    }

    @Test
    @DisplayName("块内不跨条：相邻条的内容不会粘在一起")
    void doesNotLeakAcrossArticles() {
        List<ClauseBlock> blocks = splitter.split(lines(
                "第一条 甲的内容。",
                "第二条 乙的内容。"), 600, 4);

        assertThat(blocks).hasSize(2);
        assertThat(blocks.get(0).content()).doesNotContain("乙");
        assertThat(blocks.get(1).content()).doesNotContain("甲");
    }

    @Test
    @DisplayName("行内引用「依照第三十条规定」不能被当成条标题，否则会多切一刀")
    void doesNotSplitOnInlineReference() {
        List<ClauseBlock> blocks = splitter.split(lines(
                "第一条 押品管理适用本指引，",
                "并依照第三十条规定执行。"), 600, 4);

        assertThat(blocks).hasSize(1);
        assertThat(blocks.get(0).articleNo()).isEqualTo("第一条");
        assertThat(blocks.get(0).content()).contains("第三十条规定");
    }

    @Test
    @DisplayName("超长条按（一）（二）二次切分，子块保留 article_no 且指向父块")
    void splitsOversizeArticleByItems() {
        String longBody = "本条规定了押品折算率的取值范围与担保范围，具体如下："
                + "（一）" + "甲".repeat(300) + "；"
                + "（二）" + "乙".repeat(300) + "；"
                + "（三）" + "丙".repeat(300) + "。";
        List<ClauseBlock> blocks = splitter.split(lines("第十条 " + longBody), 600, 4);

        assertThat(blocks).hasSizeGreaterThan(1);
        assertThat(blocks).allSatisfy(b -> assertThat(b.articleNo()).isEqualTo("第十条"));
        // 第一块是父块（前缀），后面的项块都指向它
        assertThat(blocks.get(0).itemNo()).isNull();
        assertThat(blocks.get(0).parentIdx()).isEqualTo(-1);
        for (int i = 1; i < blocks.size(); i++) {
            assertThat(blocks.get(i).itemNo()).isNotNull();
            assertThat(blocks.get(i).parentIdx()).isEqualTo(0);
        }
    }

    @Test
    @DisplayName("表格块独立成块，并继承所在条的条号")
    void tableBecomesOwnBlockWithArticleNo() {
        List<RawLine> input = new ArrayList<>(lines(
                "第三条 各类押品折算率如下："));
        input.add(new RawLine(1, 200, "【表格】押品类别 ｜ 折算率\n商用房 ｜ 60%", true));

        List<ClauseBlock> blocks = splitter.split(input, 600, 4);

        assertThat(blocks).hasSize(2);
        assertThat(blocks.get(1).table()).isTrue();
        assertThat(blocks.get(1).articleNo()).isEqualTo("第三条");
        assertThat(blocks.get(1).content()).contains("【表格】", "60%");
    }

    @Test
    @DisplayName("没有「第X条」体例的文档走兜底切分，不会产出 0 块")
    void fallsBackWhenNoArticleNumber() {
        List<ClauseBlock> blocks = splitter.split(lines(
                "一、押品范围包括住宅、商用房。",
                "二、折算率按评估价值计算。"), 600, 4);

        assertThat(blocks).isNotEmpty();
        assertThat(blocks.get(0).articleNo()).isNull();
    }
}
