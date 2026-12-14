package com.wjl.rag.generate;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wjl.rag.infra.RagException;
import com.wjl.rag.infra.RagProperties;
import com.wjl.rag.retrieve.RetrievedClause;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.template.NoOpTemplateRenderer;
import org.springframework.stereotype.Component;

/**
 * F4 答案生成 + F5 失败重试 / 降级的总装。
 *
 * <p>流程：拼 prompt → 调模型 → 解析 JSON → 校验引用 → 不合格就带错误原因重试 1 次 →
 * 仍不合格则降级为「知识库中未找到明确依据」。降级不是失败，是<b>设计好的出口</b>：
 * 宁可说没有，也不要给一个没依据的答案（PRD §1.1 第三个硬伤）。
 *
 * <p>为什么用 {@link NoOpTemplateRenderer}：spring-ai 的 ChatClient 默认会把
 * {@code {…}} 当模板占位符渲染，而我们的 prompt 里全是 JSON 大括号，不关掉就会把
 * 大括号吃掉。这是个很容易踩、且报错信息完全不指向根因的坑。
 */
@Component
public class AnswerGenerator {

    private static final Logger log = LoggerFactory.getLogger(AnswerGenerator.class);

    public static final String NOT_FOUND_ANSWER = "知识库中未找到明确依据";

    private final ChatClient chatClient;
    private final PromptBuilder promptBuilder;
    private final CitationValidator validator;
    private final ObjectMapper mapper;
    private final RagProperties props;

    public AnswerGenerator(ChatClient chatClient,
                           PromptBuilder promptBuilder,
                           CitationValidator validator,
                           ObjectMapper mapper,
                           RagProperties props) {
        this.chatClient = chatClient;
        this.promptBuilder = promptBuilder;
        this.validator = validator;
        this.mapper = mapper;
        this.props = props;
    }

    public AnswerResult generate(String question, List<RetrievedClause> candidates) {
        return generate(question, candidates, null);
    }

    /** @param asOf 作答时点，会写进 prompt，让模型知道这批条款属于哪个版本 */
    public AnswerResult generate(String question, List<RetrievedClause> candidates, LocalDate asOf) {
        long started = System.currentTimeMillis();
        PromptParts parts = promptBuilder.build(question, candidates, asOf);

        int maxAttempts = 1 + Math.max(0, props.getCite().getMaxRetry());
        List<String> notes = new ArrayList<>();
        int promptTokens = 0;
        int completionTokens = 0;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            String userPrompt = parts.user();
            if (attempt > 1) {
                userPrompt = userPrompt + "\n\n【上一次输出不合格】\n"
                        + String.join("；", notes.subList(Math.max(0, notes.size() - 5), notes.size()))
                        + "\n请严格按要求重新输出一个 JSON 对象；citations[].quote 必须是上面条款原文里的连续片段。";
            }

            String raw;
            try {
                ChatResponse response = chatClient.prompt()
                        .system(parts.system())
                        .user(userPrompt)
                        .templateRenderer(new NoOpTemplateRenderer())
                        .call()
                        .chatResponse();
                raw = response.getResult().getOutput().getText();
                Usage usage = response.getMetadata() == null ? null : response.getMetadata().getUsage();
                if (usage != null) {
                    promptTokens += nz(usage.getPromptTokens());
                    completionTokens += nz(usage.getCompletionTokens());
                }
            } catch (RagException e) {
                notes.add("模型调用失败：" + e.getMessage());
                log.warn("LLM 调用失败（第 {} 次）：{}", attempt, e.getMessage());
                continue;
            }

            RawAnswer parsed = parse(raw, notes);
            if (parsed == null) {
                continue;
            }

            List<Citation> proposed = new ArrayList<>();
            if (parsed.citations() != null) {
                for (RawCitation rc : parsed.citations()) {
                    if (rc == null || rc.clauseId() == null) {
                        continue;
                    }
                    proposed.add(new Citation(rc.clauseId(), null, null, null, rc.quote()));
                }
            }

            CitationValidator.Outcome outcome = validator.validate(proposed, candidates);
            if (!outcome.ok()) {
                notes.addAll(outcome.issues());
                log.info("引用校验未通过（第 {} 次），准备重试：{}", attempt, outcome.issues());
                continue;
            }
            if (parsed.answer() == null || parsed.answer().isBlank()) {
                notes.add("answer 为空");
                continue;
            }

            boolean notFound = outcome.citations().isEmpty();
            double confidence = parsed.confidence() == null
                    ? (notFound ? 0.0 : 0.6)
                    : clamp(parsed.confidence());
            long latency = System.currentTimeMillis() - started;

            return new AnswerResult(
                    notFound ? NOT_FOUND_ANSWER : parsed.answer().trim(),
                    outcome.citations(),
                    notFound ? 0.0 : confidence,
                    candidates,
                    latency,
                    promptTokens,
                    completionTokens,
                    cost(promptTokens, completionTokens),
                    attempt,
                    false,
                    List.copyOf(notes));
        }

        long latency = System.currentTimeMillis() - started;
        log.info("重试耗尽，降级为「未找到依据」。问题={} 原因={}", question, notes);
        return new AnswerResult(NOT_FOUND_ANSWER, List.of(), 0.0, candidates, latency,
                promptTokens, completionTokens, cost(promptTokens, completionTokens),
                maxAttempts, true, List.copyOf(notes));
    }

    private RawAnswer parse(String raw, List<String> notes) {
        if (raw == null || raw.isBlank()) {
            notes.add("模型输出为空");
            return null;
        }
        String json = extractJson(raw);
        if (json == null) {
            notes.add("模型输出中找不到 JSON 对象");
            return null;
        }
        try {
            return mapper.readValue(json, RawAnswer.class);
        } catch (Exception e) {
            notes.add("JSON 解析失败：" + e.getMessage());
            log.debug("JSON 解析失败，原始输出：{}", abbreviate(raw));
            return null;
        }
    }

    /** 去掉 markdown 代码块，取第一个 { 到最后一个 } —— 比正则可读，也比正则稳。 */
    static String extractJson(String raw) {
        String s = raw.trim();
        if (s.startsWith("```")) {
            int firstNewline = s.indexOf('\n');
            if (firstNewline > 0) {
                s = s.substring(firstNewline + 1);
            }
            int fence = s.lastIndexOf("```");
            if (fence >= 0) {
                s = s.substring(0, fence);
            }
        }
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return s.substring(start, end + 1);
    }

    private double cost(int promptTokens, int completionTokens) {
        return promptTokens / 1_000_000.0 * props.getPricing().getInputPerMtok()
                + completionTokens / 1_000_000.0 * props.getPricing().getOutputPerMtok();
    }

    private static double clamp(double v) {
        return Math.max(0.0, Math.min(1.0, v));
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    private static String abbreviate(String s) {
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RawAnswer(String answer, List<RawCitation> citations, Double confidence) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RawCitation(
            @JsonAlias({"clause_id", "clauseId", "id", "clause"}) Long clauseId,
            @JsonAlias({"quote", "text", "content", "原文", "引文"}) String quote) {
    }
}
