package com.wjl.rag.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wjl.rag.infra.RagProperties;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * 无 Key 时的确定性假模型，<b>仅用于联调链路</b>（{@code RAG_LLM_MODE=stub}）。
 *
 * <p>它从 PromptBuilder 拼好的 user prompt 里读出【条款 215】这样的块，
 * 取第一条条款原文的前若干字作为 quote，拼出一个合法的结构化回答。
 * 这样 F4 的 JSON 解析、F5 的引用校验、qa_log、评测跑批全都能在零成本下跑一遍。
 *
 * <p>它<b>不懂语义</b>：问什么都会答第一条条款，所以「不可答」的 2 条用例必然失败。
 * 用它跑出来的指标没有任何意义，只用来验证工程链路。
 */
public class StubChatModel implements ChatModel {

    private static final Pattern CLAUSE_BLOCK = Pattern.compile(
            "【条款\\s*(\\d+)】\\s*《([^》]*)》\\s*([^\\n（]*)(（表格）)?\\n([\\s\\S]*?)(?=\\n\\n【条款|\\n\\n【问题】|$)");

    private static final int QUOTE_LEN = 40;

    private final ObjectMapper mapper = new ObjectMapper();
    private final RagProperties.Llm cfg;

    public StubChatModel(RagProperties.Llm cfg) {
        this.cfg = cfg;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        String user = "";
        for (var message : prompt.getInstructions()) {
            if (message.getMessageType() == org.springframework.ai.chat.messages.MessageType.USER) {
                user = message.getText() == null ? "" : message.getText();
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        Matcher m = CLAUSE_BLOCK.matcher(user);
        if (m.find()) {
            long clauseId = Long.parseLong(m.group(1));
            String docTitle = m.group(2);
            String articleNo = m.group(3) == null ? "" : m.group(3).trim();
            String body = m.group(5) == null ? "" : m.group(5).replaceAll("\\s+", " ").trim();
            String quote = body.length() > QUOTE_LEN ? body.substring(0, QUOTE_LEN) : body;
            payload.put("answer", "根据《" + docTitle + "》" + articleNo + "，"
                    + (body.length() > 80 ? body.substring(0, 80) + "…" : body));
            payload.put("citations", List.of(Map.of("clause_id", clauseId, "quote", quote)));
            payload.put("confidence", 0.55);
        } else {
            payload.put("answer", "知识库中未找到明确依据");
            payload.put("citations", List.of());
            payload.put("confidence", 0.0);
        }

        String content;
        try {
            content = mapper.writeValueAsString(payload);
        } catch (Exception e) {
            content = "{\"answer\":\"知识库中未找到明确依据\",\"citations\":[],\"confidence\":0.0}";
        }

        int promptTokens = estimateTokens(user);
        int completionTokens = estimateTokens(content);
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .model(cfg.getModel() + "-stub")
                .usage(new DefaultUsage(promptTokens, completionTokens, promptTokens + completionTokens))
                .build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(content))), metadata);
    }

    /** 中文约 1.3 字符/token，只用于 stub 的成本估算，不进任何结论。 */
    private static int estimateTokens(String text) {
        return (int) Math.ceil(text.length() / 1.3);
    }
}
