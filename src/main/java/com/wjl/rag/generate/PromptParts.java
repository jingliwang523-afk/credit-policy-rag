package com.wjl.rag.generate;

import com.wjl.rag.retrieve.RetrievedClause;
import java.util.List;

/**
 * 拼好的 prompt。
 *
 * @param used 真正进入 prompt 的条款（可能因为 max-context-chars 被截断）
 */
public record PromptParts(String system, String user, List<RetrievedClause> used) {
}
