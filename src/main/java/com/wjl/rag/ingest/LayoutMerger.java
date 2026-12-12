package com.wjl.rag.ingest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 把 PDFBox 的正文行与 pdfplumber 的表格合成一条有序行流。
 *
 * <p>两者的坐标系已经在各自入口统一成「距页面顶部的距离」（越小越靠上）：
 * PDFBox 那一侧由 {@link PdfParser} 按阅读方向换算，pdfplumber 的 {@code top}
 * 本来就是距页顶距离。于是这里只做一次升序排列，不需要任何换算——
 * 早期版本在这里做 {@code pageHeight - top}，配上方向不确定的 {@code getYDirAdj()}，
 * 结果是表格插到了错的段落里，而且只有真实 PDF 才暴露，单测构造的数据发现不了。
 *
 * <p>还有一个必须处理的重复：PDF 的文字层里<b>本来就包含表格里的字</b>。
 * pdfplumber 抽一遍、PDFBox 又抽一遍，结果表格内容会以两种形态各存一份
 * （一份是规整的表格块，一份是被拍平的乱序文字），后者会污染检索和引用。
 * 所以这里把「纵坐标落在某个表格 bbox 之内」的正文行丢掉，只留表格块。
 */
public final class LayoutMerger {

    /** 行基线允许的容差：表格边框与文字基线常常差零点几个点 */
    private static final float BBOX_TOLERANCE = 1.5f;

    private LayoutMerger() {
    }

    public static List<RawLine> merge(List<RawLine> textLines, List<TableBlock> tables) {
        List<RawLine> all = new ArrayList<>(textLines.size() + tables.size());
        for (RawLine line : textLines) {
            if (!insideAnyTable(line, tables)) {
                all.add(line);
            }
        }
        for (TableBlock t : tables) {
            // 表格通常紧跟在引导句下方；+0.01 让它稳定排在同样高度的正文之后
            all.add(new RawLine(t.page(), t.top() + 0.01f, t.text(), true));
        }
        all.sort(Comparator.comparingInt(RawLine::page)
                .thenComparingDouble(RawLine::y));
        return all;
    }

    private static boolean insideAnyTable(RawLine line, List<TableBlock> tables) {
        for (TableBlock t : tables) {
            if (t.page() != line.page()) {
                continue;
            }
            if (line.y() >= t.top() - BBOX_TOLERANCE && line.y() <= t.bottom() + BBOX_TOLERANCE) {
                return true;
            }
        }
        return false;
    }
}
