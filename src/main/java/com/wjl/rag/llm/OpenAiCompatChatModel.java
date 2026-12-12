package com.wjl.rag.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.wjl.rag.infra.JsonHttpClient;
import com.wjl.rag.infra.RagException;
import com.wjl.rag.infra.RagProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * DeepSeek 的 {@link ChatModel} 实现（OpenAI 兼容协议，手写 HTTP）。
 *
 * <p>必须自己写而不是用 starter 的三个原因：
 * <ol>
 *   <li>同一个应用要同时连 DeepSeek（chat）和 SiliconFlow（embedding），
 *       单命名空间配不出两套 base-url / api-key；</li>
 *   <li>F4 要求强制 JSON，需要显式下发 {@code response_format={"type":"json_object"}}；</li>
 *   <li>成本要落到 {@code qa_log.cost}，需要精确拿 usage——自己解析比在 Advisor 里捞更直。</li>
 * </ol>
 *
 * <p>temperature 固定为配置值（默认 0）：合规场景要可复现，不要创造性。
 */
public class OpenAiCompatChatModel implements ChatModel {

    private final JsonHttpClient http;
    private final RagProperties.Llm cfg;

    public OpenAiCompatChatModel(JsonHttpClient http, RagProperties.Llm cfg) {
        this.http = http;
        this.cfg = cfg;
        if (cfg.getApiKey() == null || cfg.getApiKey().isBlank()) {
            throw new RagException("LLM_KEY_MISSING",
                    "未配置 DEEPSEEK_API_KEY。请在 .env 里填 Key，"
                            + "或设置 RAG_LLM_MODE=stub 用假模型联调链路。");
        }
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        List<Map<String, String>> messages = new ArrayList<>();
        for (Message message : prompt.getInstructions()) {
            messages.add(Map.of(
                    "role", roleOf(message),
                    "content", message.getText() == null ? "" : message.getText()));
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.getModel());
        body.put("messages", messages);
        body.put("temperature", cfg.getTemperature());
        body.put("max_tokens", cfg.getMaxTokens());
        body.put("stream", false);
        if (cfg.isJsonMode()) {
            body.put("response_format", Map.of("type", "json_object"));
        }

        JsonNode response = http.post(
                OpenAiCompatEmbeddingModel.joinUrl(cfg.getBaseUrl(), "/v1/chat/completions"),
                cfg.getApiKey(), body, Duration.ofSeconds(cfg.getTimeoutSeconds()), "LLM");

        JsonNode choices = response.get("choices");
        if (choices == null || !choices.isArray() || choices.isEmpty()) {
            throw new RagException("LLM_EMPTY_RESPONSE",
                    "LLM 返回不含 choices："
                            + (response.toString().length() > 400
                            ? response.toString().substring(0, 400) : response.toString()));
        }
        String content = choices.get(0).path("message").path("content").asText("");
        if (content.isBlank()) {
            throw new RagException("LLM_EMPTY_CONTENT", "LLM 返回空内容");
        }

        int promptTokens = response.path("usage").path("prompt_tokens").asInt(0);
        int completionTokens = response.path("usage").path("completion_tokens").asInt(0);

        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .id(response.path("id").asText(""))
                .model(response.path("model").asText(cfg.getModel()))
                .usage(new DefaultUsage(promptTokens, completionTokens, promptTokens + completionTokens))
                .build();

        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))), metadata);
    }

    private static String roleOf(Message message) {
        return switch (message.getMessageType()) {
            case SYSTEM -> "system";
            case ASSISTANT -> "assistant";
            case USER -> "user";
            default -> "user";
        };
    }
}
