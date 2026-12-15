package com.wjl.rag.ingest;

import java.util.List;

/**
 * 一批导入的结果，对应 PRD §7.1 的响应体。
 */
public record ImportResult(int imported, int clauses, List<DocImport> documents,
                           List<String> failed) {
}
