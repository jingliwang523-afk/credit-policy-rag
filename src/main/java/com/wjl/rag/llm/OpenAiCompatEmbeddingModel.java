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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/**
 * bge-m3 的 EmbeddingModel 实现（走 OpenAI 兼容的 {@code /v1/embeddings}）。
 *
 * <p>为什么自己实现而不是用 {@code spring-ai-starter-model-openai}：
 * 见 {@link JsonHttpClient} 类注释——聊天和 embedding 是两个不同的 base-url + api-key，
 * Spring AI 的单一 {@code spring.ai.openai} 命名空间表达不了。
 * 这里保留 Spring AI 的 {@link EmbeddingModel} 抽象，上层代码与厂商无关。
 *
 * <p>两个保护：
 * <ul>
 *   <li>返回维度必须等于配置维度，否则立刻报错——静默写入错维度的向量，会在查询时才炸；</li>
 *   <li>按 batch-size 分批，命中缓存的不发请求。</li>
 * </ul>
 */
public class OpenAiCompatEmbeddingModel implements EmbeddingModel {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatEmbeddingModel.class);

    private final JsonHttpClient http;
    private final EmbeddingCache cache;
    private final RagProperties.Embedding cfg;

    public OpenAiCompatEmbeddingModel(JsonHttpClient http, EmbeddingCache cache,
                                      RagProperties.Embedding cfg) {
        this.http = http;
        this.cache = cache;
        this.cfg = cfg;
        if (cfg.getApiKey() == null || cfg.getApiKey().isBlank()) {
            throw new RagException("EMBEDDING_KEY_MISSING",
                    "未配置 EMBEDDING_API_KEY。请在 .env 里填 SiliconFlow 的 Key，"
                            + "或设置 RAG_EMBEDDING_MODE=stub 用本地确定性向量联调链路。");
        }
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<String> instructions = request.getInstructions();
        List<float[]> vectors = embed(instructions);
        List<Embedding> out = new ArrayList<>(vectors.size());
        for (int i = 0; i < vectors.size(); i++) {
            out.add(new Embedding(vectors.get(i), i));
        }
        return new EmbeddingResponse(out);
    }

    @Override
    public float[] embed(Document document) {
        return embed(document.getFormattedContent());
    }

    @Override
    public float[] embed(String text) {
        return embed(List.of(text)).get(0);
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (texts.isEmpty()) {
            return List.of();
        }
        List<float[]> result = new ArrayList<>(texts.size());
        List<Integer> missingIdx = new ArrayList<>();
        List<String> missingText = new ArrayList<>();

        for (int i = 0; i < texts.size(); i++) {
            String text = texts.get(i);
            float[] hit = cache.get(EmbeddingCache.key(cfg.getModel(), text));
            result.add(hit);
            if (hit == null) {
                missingIdx.add(i);
                missingText.add(text);
            }
        }
        if (missingText.isEmpty()) {
            return result;
        }
        log.debug("Embedding 命中缓存 {}/{}，需调用 {} 条",
                texts.size() - missingText.size(), texts.size(), missingText.size());

        int batch = Math.max(1, cfg.getBatchSize());
        for (int from = 0; from < missingText.size(); from += batch) {
            int to = Math.min(from + batch, missingText.size());
            List<String> chunk = missingText.subList(from, to);
            List<float[]> vectors = callRemote(chunk);
            for (int j = 0; j < vectors.size(); j++) {
                float[] vec = vectors.get(j);
                int original = missingIdx.get(from + j);
                result.set(original, vec);
                cache.put(EmbeddingCache.key(cfg.getModel(), chunk.get(j)), vec);
            }
        }
        return result;
    }

    @Override
    public int dimensions() {
        return cfg.getDimensions();
    }

    private List<float[]> callRemote(List<String> texts) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.getModel());
        body.put("input", texts);
        body.put("encoding_format", "float");

        JsonNode response = http.post(joinUrl(cfg.getBaseUrl(), "/v1/embeddings"),
                cfg.getApiKey(), body, Duration.ofSeconds(cfg.getTimeoutSeconds()), "EMBEDDING");

        JsonNode data = response.get("data");
        if (data == null || !data.isArray() || data.size() != texts.size()) {
            throw new RagException("EMBEDDING_BAD_RESPONSE",
                    "Embedding 返回条数与请求不一致：期望 " + texts.size()
                            + "，实际 " + (data == null ? 0 : data.size()));
        }
        // 按 index 归位，避免服务端乱序
        List<float[]> vectors = new ArrayList<>(java.util.Collections.nCopies(texts.size(), null));
        for (int pos = 0; pos < data.size(); pos++) {
            JsonNode item = data.get(pos);
            int index = item.path("index").asInt(pos);
            if (index < 0 || index >= vectors.size()) {
                index = pos;
            }
            JsonNode embedding = item.get("embedding");
            if (embedding == null || !embedding.isArray()) {
                throw new RagException("EMBEDDING_BAD_RESPONSE", "Embedding 返回缺少 embedding 字段");
            }
            if (embedding.size() != cfg.getDimensions()) {
                throw new RagException("EMBEDDING_DIM_MISMATCH",
                        "Embedding 维度不符：模型 " + cfg.getModel() + " 返回 " + embedding.size()
                                + " 维，但 rag.embedding.dimensions=" + cfg.getDimensions()
                                + "（kb_clause.embedding 是 vector(" + cfg.getDimensions() + ")）");
            }
            float[] vec = new float[embedding.size()];
            for (int i = 0; i < vec.length; i++) {
                vec[i] = (float) embedding.get(i).asDouble();
            }
            vectors.set(index, vec);
        }
        return vectors;
    }

    /** base-url 已带 /v1 时不重复拼。 */
    static String joinUrl(String baseUrl, String path) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        if (base.endsWith("/v1") && path.startsWith("/v1")) {
            return base + path.substring(3);
        }
        return base + path;
    }
}
