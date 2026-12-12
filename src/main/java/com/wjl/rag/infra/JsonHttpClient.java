package com.wjl.rag.infra;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 极薄的 JSON-over-HTTP 客户端：只做「POST JSON、拿 JSON、错得清楚」。
 *
 * <p>为什么不用 Spring AI 的 OpenAI 自动配置：本项目<b>同时</b>要指向两个不同的
 * OpenAI 兼容服务（DeepSeek 聊天 + SiliconFlow embedding），base-url 和 api-key 都不同，
 * 而 Spring AI 的 {@code spring.ai.openai.*} 是单命名空间，配不出两套。
 * 与其打补丁，不如把这两次 HTTP 调用拿回来自己写——都是十几行的东西，
 * 顺带能精确控制 {@code response_format}、超时和重试。
 *
 * <p>重试策略：只对 429 / 5xx / 网络异常重试 1 次，退避 1s。4xx 直接抛，不浪费配额。
 */
@Component
public class JsonHttpClient {

    private static final Logger log = LoggerFactory.getLogger(JsonHttpClient.class);
    private static final int MAX_ATTEMPTS = 2;

    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public JsonHttpClient(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public JsonNode post(String url, String apiKey, Object payload, Duration timeout, String tag) {
        String body;
        try {
            body = mapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new RagException(tag + "_ENCODE_FAILED", "请求体序列化失败：" + e.getMessage(), e);
        }

        RagException last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(timeout)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
            try {
                HttpResponse<String> response =
                        http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                int status = response.statusCode();
                if (status / 100 == 2) {
                    return mapper.readTree(response.body());
                }
                last = new RagException(tag + "_HTTP_" + status,
                        tag + " 调用失败（HTTP " + status + "）：" + snippet(response.body()));
                if (status != 429 && status < 500) {
                    throw last;
                }
            } catch (IOException e) {
                last = new RagException(tag + "_IO_FAILED",
                        tag + " 网络异常：" + e.getMessage(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RagException(tag + "_INTERRUPTED", tag + " 调用被中断", e);
            }
            if (attempt < MAX_ATTEMPTS) {
                log.warn("{} 第 {} 次失败，1s 后重试：{}", tag, attempt, last.getMessage());
                sleep();
            }
        }
        throw last == null ? new RagException(tag + "_FAILED", tag + " 调用失败") : last;
    }

    private static String snippet(String body) {
        if (body == null) {
            return "";
        }
        String oneLine = body.replaceAll("\\s+", " ");
        return oneLine.length() > 500 ? oneLine.substring(0, 500) + "..." : oneLine;
    }

    private static void sleep() {
        try {
            Thread.sleep(1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
