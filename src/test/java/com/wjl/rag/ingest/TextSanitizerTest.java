package com.wjl.rag.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TextSanitizerTest {

    private static RawLine line(int page, float y, String text) {
        return RawLine.of(page, y, text);
    }

    private List<RawLine> document() {
        List<RawLine> lines = new ArrayList<>();
        // 第 1 页：目录页（6 条带点线引导符的目录项）
        lines.add(line(1, 40, "商业银行押品管理指引"));
        lines.add(line(1, 60, "目　录"));
        String[] chapters = {"总则", "押品范围", "押品估值", "抵押率", "押品管理", "附则"};
        for (int i = 0; i < chapters.length; i++) {
            lines.add(line(1, 80 + i * 20, "第" + (i + 1) + "章 " + chapters[i] + " ........ " + (i + 1)));
        }
        // 第 2~4 页：重复页眉 + 页码页脚 + 5 行正文（少于 5 行不参与页眉判定，所以要够行数）
        for (int p = 2; p <= 4; p++) {
            lines.add(line(p, 40, "商业银行押品管理指引"));
            lines.add(line(p, 70, "第" + p + "条 这是第" + p + "条的正文内容。"));
            lines.add(line(p, 100, "正文第二行：" + p + "。"));
            lines.add(line(p, 130, "正文第三行：" + p + "。"));
            lines.add(line(p, 160, "正文第四行：" + p + "。"));
            lines.add(line(p, 800, "第 " + (p - 1) + " 页 共 3 页"));
        }
        return lines;
    }

    @Test
    @DisplayName("页码、页眉、目录都被清掉，正文保留")
    void dropsPageNumbersHeadersAndToc() {
        TextSanitizer.Result result = new TextSanitizer().sanitize(document(), 4);

        List<String> kept = result.lines().stream().map(RawLine::text).toList();
        assertThat(kept).doesNotContain("目　录");
        assertThat(kept).noneSatisfy(t -> assertThat(t).contains("........"));
        assertThat(kept).noneSatisfy(t -> assertThat(t).contains("页 共"));
        // 目录页整页被丢，标题行不会出现在结果里
        assertThat(kept).doesNotContain("商业银行押品管理指引");
        // 正文都还在
        assertThat(kept).contains("第2条 这是第2条的正文内容。", "第4条 这是第4条的正文内容。");
        assertThat(result.dropped()).isGreaterThan(0);
    }

    @Test
    @DisplayName("只看每页首尾两行：正文中间重复的短句不会被误删")
    void doesNotDropRepeatedBodyLines() {
        List<RawLine> lines = new ArrayList<>();
        for (int p = 1; p <= 4; p++) {
            lines.add(line(p, 40, "第" + p + "条 开头。"));
            lines.add(line(p, 70, "甲"));
            lines.add(line(p, 100, "不得。"));
            lines.add(line(p, 130, "不得。"));
            lines.add(line(p, 160, "结尾内容。"));
            lines.add(line(p, 190, "乙"));
        }
        TextSanitizer.Result result = new TextSanitizer().sanitize(lines, 4);
        long kept = result.lines().stream().filter(l -> l.text().equals("不得。")).count();
        assertThat(kept).isGreaterThan(0);
    }

    @Test
    @DisplayName("行数过少的页面不参与页眉判定，避免把整页正文当页眉删掉")
    void skipsShortPagesForEdgeDetection() {
        List<RawLine> lines = new ArrayList<>();
        for (int p = 1; p <= 3; p++) {
            lines.add(line(p, 40, "第" + p + "条 短页正文。"));
            lines.add(line(p, 70, "补充说明。"));
            lines.add(line(p, 100, "再补一句。"));
        }
        TextSanitizer.Result result = new TextSanitizer().sanitize(lines, 3);
        assertThat(result.lines()).hasSize(9);
    }
}
