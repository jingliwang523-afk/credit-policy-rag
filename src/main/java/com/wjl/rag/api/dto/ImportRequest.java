package com.wjl.rag.api.dto;

/** PRD §7.1 请求体：{@code {"dir": "/data/docs"}}，留空则用配置里的默认语料目录。 */
public record ImportRequest(String dir) {
}
