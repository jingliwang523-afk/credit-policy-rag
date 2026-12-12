package com.wjl.rag.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.wjl.rag.infra.RagProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Embedding 本地缓存（PRD §10「相同文本不重复调用」）。
 *
 * <p>为什么必须做：条款切分规则一改就要重导一遍语料，300+ 条 × 每次重导都全量调 API，
 * 既费钱又容易被限流。缓存 key 用 sha256(model + 文本)，改模型自然失效。
 *
 * <p>落盘格式是最简单的 JSONL（一行一条），不需要额外中间件；300 条量级全量加载
 * 到内存也就几十毫秒。
 */
@Component
public class EmbeddingCache {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingCache.class);

    private final ObjectMapper mapper;
    private final Path file;
    private final Map<String, float[]> cache = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();

    private volatile boolean loaded;

    public EmbeddingCache(RagProperties props, ObjectMapper mapper) {
        this.mapper = mapper;
        this.file = Path.of(props.getEmbedding().getCacheFile());
    }

    public static String key(String model, String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(model.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM 不支持 SHA-256", e);
        }
    }

    public float[] get(String key) {
        ensureLoaded();
        return cache.get(key);
    }

    public void put(String key, float[] vector) {
        ensureLoaded();
        if (vector == null) {
            return;
        }
        if (cache.putIfAbsent(key, vector) == null) {
            append(key, vector);
        }
    }

    public int size() {
        ensureLoaded();
        return cache.size();
    }

    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        synchronized (writeLock) {
            if (loaded) {
                return;
            }
            loaded = true;
            if (!Files.isRegularFile(file)) {
                return;
            }
            int broken = 0;
            try {
                for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    if (line.isBlank()) {
                        continue;
                    }
                    try {
                        JsonNode node = mapper.readTree(line);
                        String k = node.path("k").asText(null);
                        JsonNode v = node.get("v");
                        if (k == null || v == null || !v.isArray()) {
                            continue;
                        }
                        float[] vec = new float[v.size()];
                        for (int i = 0; i < vec.length; i++) {
                            vec[i] = (float) v.get(i).asDouble();
                        }
                        cache.put(k, vec);
                    } catch (IOException e) {
                        broken++;
                    }
                }
            } catch (IOException e) {
                log.warn("Embedding 缓存读取失败，忽略：{}", e.getMessage());
                return;
            }
            log.info("Embedding 缓存加载 {} 条（损坏行 {}）", cache.size(), broken);
        }
    }

    private void append(String key, float[] vector) {
        synchronized (writeLock) {
            try {
                Path parent = file.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                ObjectNode node = mapper.createObjectNode();
                node.put("k", key);
                ArrayNode arr = node.putArray("v");
                for (float f : vector) {
                    arr.add(f);
                }
                Files.writeString(file, mapper.writeValueAsString(node) + System.lineSeparator(),
                        StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException e) {
                // 缓存写失败只影响下次重算，不能让导入失败
                log.warn("Embedding 缓存写入失败（不影响导入）：{}", e.getMessage());
            }
        }
    }
}
