package com.wjl.rag.ingest;

import java.util.List;

/**
 * 表格旁路抽取结果（pdfplumber）。
 *
 * @param page PDF 页码，从 1 开始
 * @param top  距页顶距离（pdfplumber 坐标系，向下为正）
 * @param text 已渲染成「表头 + 行」的扁平文本，直接作为条款块内容
 */
public record TableBlock(int index, int page, float top, float bottom, float x0, float x1,
                         List<String> header, List<List<String>> rows, String text) {
}
