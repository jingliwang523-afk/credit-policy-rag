package com.wjl.rag.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wjl.rag.infra.RagProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 元数据解析：人工配置优先，其次从文件名/正文里猜，猜不到就留空。
 *
 * <p>配置来源有两个（按优先级）：
 * <ol>
 *   <li>环境变量 {@code DOC_META_OVERRIDES} 里的一段 JSON；</li>
 *   <li>{@code <docs-dir>/meta.json}——更趁手，放好 PDF 顺手写个 json 即可。</li>
 * </ol>
 *
 * <p>格式（key 可以是文件名或去掉扩展名的文件名）：
 * <pre>
 * {
 *   "商业银行押品管理指引.pdf": {
 *     "title": "商业银行押品管理指引",
 *     "doc_no": "银监发〔2017〕16号",
 *     "version": "2017",
 *     "effective_from": "2017-04-26",
 *     "status": "EFFECTIVE"
 *   }
 * }
 * </pre>
 *
 * <p>PRD §6 说得很清楚：{@code effective_from / effective_to / status} 本期只写不用。
 * 所以这里没有「按生效日期过滤」的逻辑，别在这里加——那是 v1.1 的事。
 */
@Component
public class DocumentMetaResolver {

    private static final Logger log = LoggerFactory.getLogger(DocumentMetaResolver.class);
    private static final Pattern YEAR = Pattern.compile("(19|20)\\d{2}");

    private final RagProperties props;
    private final ObjectMapper mapper;
    private volatile Map<String, JsonNode> overrides;

    public DocumentMetaResolver(RagProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    public DocumentMeta resolve(Path pdf, ParsedDoc parsed) {
        String fileName = pdf.getFileName().toString();
        String stem = fileName.contains(".")
                ? fileName.substring(0, fileName.lastIndexOf('.')) : fileName;

        JsonNode override = lookup(fileName);
        if (override == null) {
            override = lookup(stem);
        }

        String title = text(override, "title", "title");
        if (title == null || title.isBlank()) {
            title = stem;
        }
        String docNo = text(override, "doc_no", "docNo");
        if (docNo == null || docNo.isBlank()) {
            docNo = parsed.docNo();
        }
        String version = text(override, "version", "version");
        if (version == null || version.isBlank()) {
            Matcher m = YEAR.matcher(title);
            version = m.find() ? m.group() : null;
        }
        LocalDate effectiveFrom = date(override, "effective_from", "effectiveFrom");
        LocalDate effectiveTo = date(override, "effective_to", "effectiveTo");
        String status = text(override, "status", "status");
        if (status == null || status.isBlank()) {
            status = "EFFECTIVE";
        }

        return new DocumentMeta(title, docNo, version, effectiveFrom, effectiveTo,
                status, pdf.toAbsolutePath().toString());
    }

    private JsonNode lookup(String key) {
        Map<String, JsonNode> map = overrides();
        return map.get(key);
    }

    private Map<String, JsonNode> overrides() {
        Map<String, JsonNode> local = overrides;
        if (local != null) {
            return local;
        }
        synchronized (this) {
            if (overrides != null) {
                return overrides;
            }
            Map<String, JsonNode> loaded = new HashMap<>();
            String inline = props.getIngest().getMetaOverrides();
            if (inline != null && !inline.isBlank()) {
                merge(loaded, inline, "DOC_META_OVERRIDES");
            }
            Path file = Path.of(props.getIngest().getDocsDir()).resolve("meta.json");
            if (Files.isRegularFile(file)) {
                try {
                    merge(loaded, Files.readString(file), file.toString());
                } catch (IOException e) {
                    log.warn("读取 meta.json 失败，忽略：{}", e.getMessage());
                }
            }
            overrides = loaded;
            return loaded;
        }
    }

    private void merge(Map<String, JsonNode> target, String json, String source) {
        try {
            JsonNode root = mapper.readTree(json);
            Iterator<Map.Entry<String, JsonNode>> it = root.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> entry = it.next();
                target.put(entry.getKey(), entry.getValue());
            }
            log.info("已加载元数据覆盖 {} 条（来源：{}）", target.size(), source);
        } catch (IOException e) {
            log.warn("元数据覆盖 JSON 解析失败（来源：{}）：{}", source, e.getMessage());
        }
    }

    private static String text(JsonNode node, String... keys) {
        if (node == null) {
            return null;
        }
        for (String key : keys) {
            JsonNode v = node.get(key);
            if (v != null && !v.isNull()) {
                return v.asText();
            }
        }
        return null;
    }

    private static LocalDate date(JsonNode node, String... keys) {
        String raw = text(node, keys);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (RuntimeException e) {
            return null;
        }
    }
}
