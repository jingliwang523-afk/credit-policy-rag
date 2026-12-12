package com.wjl.rag.ingest;

import java.util.List;

/**
 * 条款级切分结果（F2）。
 *
 * @param chapter   章标题，形如「第二章 押品范围」，可空
 * @param articleNo 条号，形如「第三十条」；表格块继承所在条的条号
 * @param itemNo    项号，形如「（一）」，仅超长条二次切分时才有
 * @param parentIdx 父块在本列表中的下标（用于写 parent_id），无父块为 -1
 */
public record ClauseBlock(String chapter,
                          String articleNo,
                          String itemNo,
                          String content,
                          boolean table,
                          int parentIdx) {

    public boolean hasParent() {
        return parentIdx >= 0;
    }

    /** 便于日志/报告展示的短标识 */
    public String label() {
        if (articleNo == null) {
            return "(无条号)";
        }
        return itemNo == null ? articleNo : articleNo + itemNo;
    }
}
