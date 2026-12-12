package com.wjl.rag.infra;

/**
 * 统一异常，带错误码（技术选型 §6：不要让 LLM 的异常直接抛到接口层）。
 */
public class RagException extends RuntimeException {

    private final String code;

    public RagException(String code, String message) {
        super(message);
        this.code = code;
    }

    public RagException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public static RagException of(String code, String message) {
        return new RagException(code, message);
    }
}
