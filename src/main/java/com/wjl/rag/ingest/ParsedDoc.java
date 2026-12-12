package com.wjl.rag.ingest;

import java.util.List;

/**
 * 一份 PDF 解析后的中间结果。正文走 PDFBox，表格走 pdfplumber 旁路，最后在
 * {@link LayoutMerger} 里按 (page, 距页顶距离) 合并成一条有序的「行流」。
 */
public record ParsedDoc(String title,
                        String docNo,
                        List<RawLine> lines,
                        int pageCount,
                        int droppedLines) {
}
