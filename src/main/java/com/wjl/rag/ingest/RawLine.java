package com.wjl.rag.ingest;

/**
 * PDF 抽出来的一行文本 + 位置。
 *
 * <p><b>{@code y} 是「距页面顶部的距离」，越小越靠上。</b>这一点必须统一，否则
 * 表格和正文两条来源没法比较。PDFBox 的 {@code getYDirAdj()} 在不同 PDF / 不同字体
 * 子集下方向并不一致（有的从页底起算、有的从页顶起算），所以 {@link PdfParser}
 * 会先按「行流的实际阅读顺序」判断方向，再统一换算成距页顶距离。
 *
 * <p>踩过的坑：不统一时，同一页里的条文会整体倒序，
 * 表现为「第五条」出现在「第一条」之前，且每条的内容挂到上一条头上——
 * 切分看着成功，实际全错位。
 *
 * @param page  页码，从 1 开始
 * @param y     距页面顶部的距离（PDF 用户空间单位）
 * @param text  行文本
 * @param table 是否是表格旁路合成的「行」
 */
public record RawLine(int page, float y, String text, boolean table) {

    public static RawLine of(int page, float y, String text) {
        return new RawLine(page, y, text, false);
    }
}
