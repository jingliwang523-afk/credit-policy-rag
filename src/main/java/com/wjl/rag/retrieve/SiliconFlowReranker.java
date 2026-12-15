package com.wjl.rag.retrieve;

import com.fasterxml.jackson.databind.JsonNode;
import com.wjl.rag.infra.JsonHttpClient;
import com.wjl.rag.infra.RagProperties;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * SiliconFlow 的 BAAI/bge-reranker-v2-m3 重排实现。
 *
 * <p>接口形态（已实测）：{@code POST /v1/rerank}，body 带
 * {@code model / query / documents / top_n}，返回
 * {@code results[].index + relevance_score}（0~1，越大越相关）。
 *
 * <p>为什么用 bge-reranker 而不是再调一个 LLM：rerank 模型单条是毫秒级、成本极低，
 * 而且给你的就是一个可比较的分数——正好用来做「相关性兜底」的阈值。
 *
 * <p>失败策略：网络异常、返回结构不对、没配 key —— 一律<b>退回 RRF 顺序</b>，
 * 记一条 warn。重排是精度优化，不能让整个问答挂掉。
 */
@Component
public class SiliconFlowReranker implements Reranker {

    private static final Logger log = LoggerFactory.getLogger(SiliconFlowReranker.class);

    private final JsonHttpClient http;
    private final RagProperties props;

    public SiliconFlowReranker(JsonHttpClient http, RagProperties props) {
        this.http = http;
        this.props = props;
    }

    @Override
    public boolean available() {
        RagProperties.Retrieve.Rerank cfg = props.getRetrieve().getRerank();
        return cfg.isEnabled() && cfg.getApiKey() != null && !cfg.getApiKey().isBlank();
    }

    @Override
    public List<RetrievedClause> rerank(String query, List<RetrievedClause> candidates,
                                        int topK, double minScore) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        RagProperties.Retrieve.Rerank cfg = props.getRetrieve().getRerank();
        if (!available()) {
            return candidates.stream().limit(topK).toList();
        }

        try {
            List<String> documents = new ArrayList<>(candidates.size());
            for (RetrievedClause c : candidates) {
                // 重排的输入也带上「文件名 + 条号」：用户问「第三十条规定了什么」时，
                // 只看正文会让 article_no 这个信号完全丢失（实测：向量能找到、重排却把它排掉）
                documents.add((c.docTitle() == null ? "" : c.docTitle() + " ")
                        + (c.docNo() == null ? "" : c.docNo() + " ")
                        + (c.articleNo() == null ? "" : c.articleNo() + " ")
                        + (c.itemNo() == null ? "" : c.itemNo() + " ")
                        + (c.content() == null ? "" : c.content()));
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", cfg.getModel());
            body.put("query", query);
            body.put("documents", documents);
            body.put("top_n", candidates.size());
            body.put("return_documents", false);

            JsonNode response = http.post(joinUrl(cfg.getBaseUrl(), "/v1/rerank"),
                    cfg.getApiKey(), body,
                    Duration.ofSeconds(cfg.getTimeoutSeconds()), "RERANK");

            JsonNode results = response.get("results");
            if (results == null || !results.isArray()) {
                log.warn("Rerank 返回缺 results，退回 RRF 顺序");
                return candidates.stream().limit(topK).toList();
            }

            List<Scored> scored = new ArrayList<>();
            for (JsonNode item : results) {
                int index = item.path("index").asInt(-1);
                if (index < 0 || index >= candidates.size()) {
                    continue;
                }
                scored.add(new Scored(candidates.get(index), item.path("relevance_score").asDouble()));
            }
            if (scored.isEmpty()) {
                log.warn("Rerank 没有返回有效结果，退回 RRF 顺序");
                return candidates.stream().limit(topK).toList();
            }
            scored.sort(Comparator.comparingDouble(Scored::score).reversed());

            // 相关性兜底：分数低于阈值的直接丢弃（宁可不答，也不把不相关条款塞进 prompt）
            List<RetrievedClause> out = new ArrayList<>(topK);
            for (Scored s : scored) {
                if (s.score() < minScore) {
                    continue;
                }
                out.add(withScore(s.clause(), s.score()));
                if (out.size() >= topK) {
                    break;
                }
            }
            log.debug("Rerank：候选 {} → 保留 {}（minScore={}）", candidates.size(), out.size(), minScore);
            return out;
        } catch (RuntimeException e) {
            log.warn("Rerank 失败，退回 RRF 顺序：{}", e.getMessage());
            return candidates.stream().limit(topK).toList();
        }
    }

    private static String joinUrl(String baseUrl, String path) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        if (base.endsWith("/v1") && path.startsWith("/v1")) {
            return base + path.substring(3);
        }
        return base + path;
    }

    private static RetrievedClause withScore(RetrievedClause c, double score) {
        return new RetrievedClause(c.id(), c.docId(), c.docTitle(), c.docNo(), c.chapter(),
                c.articleNo(), c.itemNo(), c.content(), c.table(), score, c.parentContent());
    }

    private record Scored(RetrievedClause clause, double score) {
    }
}
