package com.wjl.rag.repo;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wjl.rag.generate.AnswerResult;
import com.wjl.rag.retrieve.RetrievedClause;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * qa_log 落库（PRD §5「每次问答记录问题、命中条款、答案、耗时、成本」）。
 *
 * <p>写日志失败绝不能让问答失败：catch 掉，记 warn，用户照常拿到答案。
 */
@Repository
public class QaLogRepository {

    private static final Logger log = LoggerFactory.getLogger(QaLogRepository.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public QaLogRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public void log(String question, AnswerResult result) {
        try {
            List<Long> ids = result.candidates() == null ? List.of()
                    : result.candidates().stream().map(RetrievedClause::id).toList();
            String arrayLiteral = toPgArray(ids);
            String citationsJson = mapper.writeValueAsString(result.citations());
            jdbc.update("""
                    INSERT INTO qa_log (question, retrieved, answer, citations, latency_ms, cost)
                    VALUES (?, CAST(? AS bigint[]), ?, CAST(? AS jsonb), ?, ?)
                    """,
                    question,
                    arrayLiteral,
                    result.answer(),
                    citationsJson,
                    (int) result.latencyMs(),
                    java.math.BigDecimal.valueOf(result.cost())
                            .setScale(6, java.math.RoundingMode.HALF_UP));
        } catch (JsonProcessingException e) {
            log.warn("qa_log 引用序列化失败，跳过落库：{}", e.getMessage());
        } catch (RuntimeException e) {
            log.warn("qa_log 落库失败，不影响本次回答：{}", e.getMessage());
        }
    }

    private static String toPgArray(List<Long> ids) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(ids.get(i));
        }
        return sb.append('}').toString();
    }
}
