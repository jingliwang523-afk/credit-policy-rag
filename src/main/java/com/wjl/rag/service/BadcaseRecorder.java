package com.wjl.rag.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.wjl.rag.generate.AnswerResult;
import com.wjl.rag.retrieve.RetrievedClause;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * F5 的落地要求：「仍失败则返回『未找到依据』，<b>并记录 badcase</b>」。
 *
 * <p>为什么单独落一个文件而不是塞进 {@code qa_log}：qa_log 是 PRD §6 定死的表结构，
 * 加列要改表；而 badcase 是调 prompt 时的「待办清单」，需要能被一条命令捞出来看
 * （{@code cat data/tmp/badcases.jsonl}）。两者生命周期也不同，不该混。
 *
 * <p>写失败只记 warn：记录 badcase 是运维便利，不能反过来影响用户拿到答案。
 */
@Component
public class BadcaseRecorder {

    private static final Logger log = LoggerFactory.getLogger(BadcaseRecorder.class);

    private final Path file;
    private final ObjectMapper mapper;

    public BadcaseRecorder(ObjectMapper mapper) {
        this.mapper = mapper;
        this.file = Path.of("./data/tmp/badcases.jsonl");
    }

    public void record(String question, AnswerResult result) {
        try {
            ObjectNode node = mapper.createObjectNode();
            node.put("at", Instant.now().toString());
            node.put("question", question);
            node.put("reason", String.join("；", result.notes()));
            node.put("attempts", result.attempts());
            List<Long> ids = result.candidates() == null ? List.of()
                    : result.candidates().stream().map(RetrievedClause::id).toList();
            node.set("retrieved", mapper.valueToTree(ids));
            node.put("modelAnswer", result.answer());

            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, mapper.writeValueAsString(node) + System.lineSeparator(),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException e) {
            log.warn("badcase 记录失败（不影响回答）：{}", e.getMessage());
        }
    }
}
