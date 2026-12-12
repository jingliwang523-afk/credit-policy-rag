package com.wjl.rag.ingest;

import java.time.LocalDate;

/**
 * 文档元数据（PRD F1）。MVP 阶段允许人工填写：正则抽取是 v1.1 的事。
 */
public record DocumentMeta(String title,
                           String docNo,
                           String version,
                           LocalDate effectiveFrom,
                           LocalDate effectiveTo,
                           String status,
                           String sourcePath) {
}
