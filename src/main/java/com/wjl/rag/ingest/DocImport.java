package com.wjl.rag.ingest;

/**
 * 单份文件的导入结果。
 *
 * @param clauses     本文件写入的条款块数
 * @param tables      其中表格块数
 * @param droppedLines 清洗掉的页码/页眉/页脚/目录行数
 */
public record DocImport(String file,
                        String title,
                        String docNo,
                        long docId,
                        int clauses,
                        int tables,
                        int pages,
                        int droppedLines) {
}
