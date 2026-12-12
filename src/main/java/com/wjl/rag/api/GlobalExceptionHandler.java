package com.wjl.rag.api;

import com.wjl.rag.infra.RagException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 统一错误出口（技术选型 §6）：客户端只看到 {@code {code, message}}，
 * 不漏栈、不漏 Key。（技术选型 §6：不要让 LLM 的异常直接抛到接口层。）
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(RagException.class)
    public ResponseEntity<Map<String, Object>> handleRag(RagException e) {
        log.warn("业务异常 [{}] {}", e.getCode(), e.getMessage());
        HttpStatus status = switch (e.getCode()) {
            case "DOCS_DIR_NOT_FOUND", "NO_PDF_FOUND" -> HttpStatus.NOT_FOUND;
            case "LLM_KEY_MISSING", "EMBEDDING_KEY_MISSING" -> HttpStatus.SERVICE_UNAVAILABLE;
            case "PDF_NO_TEXT", "PDF_PARSE_FAILED", "NO_CLAUSE_SPLIT" -> HttpStatus.UNPROCESSABLE_ENTITY;
            default -> HttpStatus.INTERNAL_SERVER_ERROR;
        };
        return ResponseEntity.status(status).body(body(e.getCode(), e.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .findFirst()
                .orElse("参数不合法");
        return ResponseEntity.badRequest().body(body("BAD_REQUEST", message));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnexpected(Exception e) {
        log.error("未预期异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(body("INTERNAL_ERROR", "服务内部错误，请查看服务端日志"));
    }

    private static Map<String, Object> body(String code, String message) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("code", code);
        map.put("message", message);
        return map;
    }
}
