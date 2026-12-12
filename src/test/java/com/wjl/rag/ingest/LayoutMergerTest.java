package com.wjl.rag.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class LayoutMergerTest {

    private static final List<RawLine> TEXT = List.of(
            RawLine.of(1, 20, "A"),
            RawLine.of(1, 40, "B"),
            RawLine.of(1, 60, "C"),
            RawLine.of(1, 80, "D"));

    @Test
    @DisplayName("表格按「距页顶距离」插到正文的正确位置，而不是追加到末尾")
    void insertsTableAtCorrectPosition() {
        // bbox 只覆盖 65~69，不含任何正文行的基线，用来单独验证「插入位置」
        TableBlock table = new TableBlock(0, 1, 65f, 69f, 0, 0, List.of(), List.of(), "TABLE");

        List<RawLine> merged = LayoutMerger.merge(TEXT, List.of(table));

        assertThat(merged).extracting(RawLine::text).containsExactly("A", "B", "C", "TABLE", "D");
        assertThat(merged.get(3).table()).isTrue();
    }

    @Test
    @DisplayName("表格在页面最上方时排在该页第一条之前")
    void tableAtTopGoesFirst() {
        List<RawLine> text = List.of(
                RawLine.of(2, 50, "正文"),
                RawLine.of(1, 300, "上一页末尾"));
        TableBlock table = new TableBlock(0, 1, 10f, 40f, 0, 0, List.of(), List.of(), "TABLE");

        List<RawLine> merged = LayoutMerger.merge(text, List.of(table));

        assertThat(merged).extracting(RawLine::text).containsExactly("TABLE", "上一页末尾", "正文");
    }

    @Test
    @DisplayName("落在表格 bbox 内的正文行被丢弃，避免表格内容被抽两遍")
    void dropsTextLinesInsideTableBbox() {
        List<RawLine> text = List.of(
                RawLine.of(1, 20, "引导句："),
                RawLine.of(1, 70, "押品类别抵质押率上限"),
                RawLine.of(1, 90, "住宅70%"),
                RawLine.of(1, 200, "表格后的正文。"));
        TableBlock table = new TableBlock(0, 1, 60f, 120f, 0, 0, List.of(), List.of(), "TABLE");

        List<RawLine> merged = LayoutMerger.merge(text, List.of(table));

        assertThat(merged).extracting(RawLine::text)
                .containsExactly("引导句：", "TABLE", "表格后的正文。");
    }
}
