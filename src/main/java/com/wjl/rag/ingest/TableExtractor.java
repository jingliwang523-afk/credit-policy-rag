package com.wjl.rag.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wjl.rag.infra.RagProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 表格旁路：调 {@code scripts/tables_extract.py}（pdfplumber）抽表格。
 *
 * <p>设计取舍（PRD §10 风险「PDF 表格解析失败」）：这一路<b>永远不抛异常</b>。
 * python 缺失、脚本报错、超时、JSON 不合法——一律记一条 warn 并返回空列表，
 * 导入流程继续跑。表格按纯文本降级，最多是 4 条表格题召回差一点，
 * 不会让整批语料导不进去。
 */
@Component
public class TableExtractor {

    private static final Logger log = LoggerFactory.getLogger(TableExtractor.class);
    private static final int MAX_TABLES = 500;

    private final RagProperties props;
    private final ObjectMapper mapper;

    /** 出错一次就别再每份文件都试一遍，避免导入 4 份文件刷 4 次同样的错 */
    private volatile boolean disabled = false;

    public TableExtractor(RagProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    public List<TableBlock> extract(Path pdf) {
        RagProperties.Table cfg = props.getTable();
        if (!cfg.isEnabled() || disabled) {
            return List.of();
        }
        Path script = Path.of(cfg.getScript());
        if (!Files.isRegularFile(script)) {
            log.warn("表格抽取脚本不存在，按纯文本降级：{}", script.toAbsolutePath());
            disabled = true;
            return List.of();
        }

        Path outFile = null;
        Path errFile = null;
        try {
            outFile = Files.createTempFile("tables-", ".json");
            errFile = Files.createTempFile("tables-", ".err");
            String python = resolvePython(cfg.getPython());
            List<String> cmd = List.of(python,
                    script.toAbsolutePath().toString(),
                    pdf.toAbsolutePath().toString());
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectOutput(outFile.toFile());
            pb.redirectError(errFile.toFile());
            pb.environment().put("PYTHONIOENCODING", "utf-8");

            Process process = pb.start();
            boolean finished = process.waitFor(cfg.getTimeoutSeconds(), TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                log.warn("表格抽取超时（{}s），按纯文本降级：{}", cfg.getTimeoutSeconds(), pdf.getFileName());
                return List.of();
            }
            if (process.exitValue() != 0) {
                log.warn("表格抽取退出码 {}：{}", process.exitValue(), readTail(errFile));
                return List.of();
            }
            return parse(outFile, pdf);
        } catch (IOException e) {
            log.warn("表格抽取无法执行（{}），按纯文本降级：{}", e.getMessage(), pdf.getFileName());
            disabled = true;
            return List.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        } finally {
            deleteQuietly(outFile);
            deleteQuietly(errFile);
        }
    }

    private List<TableBlock> parse(Path jsonFile, Path pdf) throws IOException {
        String body = Files.readString(jsonFile, StandardCharsets.UTF_8);
        if (body.isBlank()) {
            return List.of();
        }
        JsonNode root = mapper.readTree(body);
        JsonNode error = root.get("error");
        if (error != null && !error.isNull()) {
            log.warn("表格抽取报告错误，按纯文本降级：{}", error.asText());
            return List.of();
        }
        JsonNode tables = root.get("tables");
        if (tables == null || !tables.isArray() || tables.isEmpty()) {
            return List.of();
        }

        List<TableBlock> result = new ArrayList<>();
        for (JsonNode t : tables) {
            String text = t.path("text").asText("");
            if (text.isBlank()) {
                continue;
            }
            List<String> header = new ArrayList<>();
            t.path("header").forEach(n -> header.add(n.asText()));

            List<List<String>> rows = new ArrayList<>();
            t.path("rows").forEach(rowNode -> {
                List<String> row = new ArrayList<>();
                rowNode.forEach(cell -> row.add(cell.asText()));
                rows.add(row);
            });

            result.add(new TableBlock(
                    t.path("index").asInt(result.size()),
                    t.path("page").asInt(1),
                    (float) t.path("top").asDouble(0),
                    (float) t.path("bottom").asDouble(0),
                    (float) t.path("x0").asDouble(0),
                    (float) t.path("x1").asDouble(0),
                    header, rows, text));
            if (result.size() >= MAX_TABLES) {
                break;
            }
        }
        log.info("表格旁路：{} 抽取到 {} 个表格块", pdf.getFileName(), result.size());
        return result;
    }

    private String resolvePython(String configured) {
        if (configured != null && !configured.isBlank() && Files.isExecutable(Path.of(configured))) {
            return configured;
        }
        // 容器里通常就是 /usr/bin/python3，本机可能是 ./.venv/bin/python3
        for (String candidate : List.of("python3", "/usr/bin/python3")) {
            if (Files.isExecutable(Path.of(candidate)) || !candidate.contains("/")) {
                return candidate;
            }
        }
        return configured;
    }

    private static String readTail(Path file) {
        try {
            String s = Files.readString(file, StandardCharsets.UTF_8);
            return s.length() > 600 ? s.substring(s.length() - 600) : s;
        } catch (IOException e) {
            return "";
        }
    }

    private static void deleteQuietly(Path p) {
        if (p == null) {
            return;
        }
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
            // 临时文件清理失败不影响业务
        }
    }
}
