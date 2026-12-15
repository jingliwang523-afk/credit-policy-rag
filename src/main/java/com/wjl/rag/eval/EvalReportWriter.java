package com.wjl.rag.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wjl.rag.infra.RagProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 评测结果输出：终端摘要 + {@code eval/report.md} + 明细 CSV + 机器可读 JSON。
 *
 * <p>PRD F6 只要求「终端打印 + report.md 输出 4 个指标」。多出来的 CSV 是为了人工复核：
 * 「答案正确率」这一项最终得人看一眼，把答案原文摊在表里比翻日志快得多。
 */
@Component
public class EvalReportWriter {

    private static final Logger log = LoggerFactory.getLogger(EvalReportWriter.class);

    private final RagProperties props;
    private final ObjectMapper mapper;

    public EvalReportWriter(RagProperties props, ObjectMapper mapper) {
        this.props = props;
        this.mapper = mapper;
    }

    public void write(EvalReport report) {
        print(report);
        writeMarkdown(report);
        writeCsv(report);
        writeJson(report);
    }

    private void print(EvalReport r) {
        String nl = System.lineSeparator();
        StringBuilder sb = new StringBuilder();
        sb.append(nl).append("================ 授信政策 RAG · 评测结果 ================").append(nl);
        sb.append(String.format(Locale.ROOT, "语料 %d 块 | top-%d | 检索=%s | Rerank=%s | 时效过滤=%s%s | max-chars=%d%n",
                r.clauseCount(), r.topK(), r.hybrid() ? "向量+BM25(RRF)" : "纯向量",
                r.rerank() ? "开" : "关",
                r.effectiveFilter() ? "开" : "关",
                r.effectiveAsOf() == null || r.effectiveAsOf().isBlank() ? "" : "（参考日 " + r.effectiveAsOf() + "）",
                r.chunkMaxChars()));
        sb.append(String.format(Locale.ROOT, "LLM %s/%s | Embedding %s/%s%n",
                r.llmMode(), r.llmModel(), r.embeddingMode(), r.embeddingModel()));
        sb.append("-------------------------------------------------------").append(nl);
        sb.append(String.format(Locale.ROOT, "Hit@5          %.2f   (%d 题，其中关键词代理 %d)%n",
                r.hitAt5(), r.hitSample(), r.keywordProxyCount()));
        sb.append(String.format(Locale.ROOT, "带引用答案占比  %.2f%n", r.answerWithCitation()));
        sb.append(String.format(Locale.ROOT, "引用校验通过率  %.2f%n", r.citationVerified()));
        sb.append(String.format(Locale.ROOT, "答案正确率      %.2f   (自动判定，需人工复核)%n", r.answerAccuracy()));
        sb.append(String.format(Locale.ROOT, "不可答正确率    %.2f%n", r.refusalCorrect()));
        sb.append(String.format(Locale.ROOT, "降级率          %.2f%n", r.degradedRate()));
        sb.append(String.format(Locale.ROOT, "延迟 avg/p95    %.0f / %.0f ms%n",
                r.avgLatencyMs(), r.p95LatencyMs()));
        sb.append(String.format(Locale.ROOT, "成本 合计/单次  %.4f / %.4f 元%n", r.totalCost(), r.avgCost()));
        sb.append("-------------------------------------------------------").append(nl);
        if (r.keywordProxyCount() > 0) {
            sb.append("⚠ 有 ").append(r.keywordProxyCount())
                    .append(" 题的 gold 靠关键词代理，严格 Hit@5 需补 gold_clause_ids").append(nl);
        }
        if ("stub".equals(r.llmMode()) || "stub".equals(r.embeddingMode())) {
            sb.append("⚠ 当前处于 stub 模式（无 Key 联调），本组数字不能作为任何结论").append(nl);
        }
        sb.append("报告：").append(props.getEval().getReport()).append(nl);
        sb.append("======================================================").append(nl);
        System.out.print(sb);
    }

    private void writeMarkdown(EvalReport r) {
        Path file = Path.of(props.getEval().getReport());
        StringBuilder sb = new StringBuilder();
        sb.append("# 授信政策 RAG · 评测报告\n\n");
        sb.append("> 生成时间：")
                .append(ZonedDateTime.now(java.time.ZoneId.of("Asia/Shanghai"))
                        .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
                .append("\n\n");

        sb.append("## 0. 本次跑批的参数\n\n");
        sb.append("| 项 | 值 |\n|---|---|\n");
        sb.append("| 语料规模 | ").append(r.clauseCount()).append(" 个条款块 |\n");
        sb.append("| 检索 | top-").append(r.topK()).append("，")
                .append(r.hybrid() ? "pgvector 余弦 + BM25，RRF 融合（k=60）" : "pgvector 余弦（纯向量）")
                .append(" |\n");
        sb.append("| Rerank | ").append(r.rerank() ? "开启" : "**关闭**").append(" |\n");
        sb.append("| 版本时效过滤 | ")
                .append(r.effectiveFilter() ? "开启" : "**关闭**")
                .append(r.effectiveAsOf() == null || r.effectiveAsOf().isBlank() ? "（参考日=今天）"
                        : "（参考日 " + r.effectiveAsOf() + "）")
                .append(" |\n");
        sb.append("| 切分 | max-chars=").append(r.chunkMaxChars()).append(" |\n");
        sb.append("| LLM | ").append(r.llmMode()).append(" / ").append(r.llmModel()).append(" |\n");
        sb.append("| Embedding | ").append(r.embeddingMode()).append(" / ")
                .append(r.embeddingModel()).append(" |\n");
        sb.append("| 用例数 | ").append(r.total()).append(" |\n\n");

        sb.append("## 1. 四个核心指标\n\n");
        sb.append("| 指标 | 实测 | PRD 目标 | 判定 |\n|---|---|---|---|\n");
        sb.append(metric("Hit@5", r.hitAt5(), "≥ 0.80", r.hitAt5() >= 0.80));
        sb.append(metric("答案正确率（自动判定）", r.answerAccuracy(), "≥ 0.60", r.answerAccuracy() >= 0.60));
        sb.append(metric("引用校验通过率", r.citationVerified(), "= 1.00", r.citationVerified() >= 0.999));
        sb.append(metric("平均延迟", r.avgLatencyMs(), "< 8000 ms", r.avgLatencyMs() < 8000));
        sb.append("\n");
        sb.append("- 带引用答案占比：**").append(fmt(r.answerWithCitation()))
                .append("**（PRD F4 目标 ≥ 0.90）\n");
        sb.append("- 不可答正确率：**").append(fmt(r.refusalCorrect()))
                .append("**（不可答题应明确说「未找到」）\n");
        sb.append("- 降级率：**").append(fmt(r.degradedRate()))
                .append("**（重试后仍无有效引用的比例）\n");
        sb.append("- P95 延迟：**").append(Math.round(r.p95LatencyMs())).append(" ms**\n");
        sb.append("- 单次成本：**").append(String.format(Locale.ROOT, "%.6f", r.avgCost()))
                .append(" 元**（合计 ").append(String.format(Locale.ROOT, "%.4f", r.totalCost()))
                .append(" 元）\n\n");

        sb.append("## 1.5 按题型分组（看哪类题在拖后腿）\n\n");
        sb.append("| 类别 | 题数 | Hit@5 | 答案正确率 | 平均延迟 ms |\n|---|---|---|---|---|\n");
        Map<String, List<CaseResult>> byCategory = new LinkedHashMap<>();
        for (CaseResult c : r.cases()) {
            byCategory.computeIfAbsent(c.category(), k -> new java.util.ArrayList<>()).add(c);
        }
        for (Map.Entry<String, List<CaseResult>> e : byCategory.entrySet()) {
            List<CaseResult> list = e.getValue();
            long hitAnswered = list.stream().filter(c -> c.hit() != null).count();
            long hitTrue = list.stream().filter(c -> Boolean.TRUE.equals(c.hit())).count();
            long okTrue = list.stream().filter(CaseResult::answerOk).count();
            double avgLatency = list.stream().mapToLong(CaseResult::latencyMs).average().orElse(0);
            sb.append("| ").append(e.getKey()).append(" | ").append(list.size())
                    .append(" | ").append(hitAnswered == 0 ? "-" :
                            fmt((double) hitTrue / hitAnswered))
                    .append(" | ").append(fmt((double) okTrue / list.size()))
                    .append(" | ").append(Math.round(avgLatency)).append(" |\n");
        }
        sb.append("\n## 2. PRD §8 验收对照\n\n");
        sb.append("| 验收项 | 实测 | 结论 |\n|---|---|---|\n");
        sb.append(row("条款块 ≥ 250", String.valueOf(r.clauseCount()), r.clauseCount() >= 250));
        sb.append(row("Hit@5 ≥ 0.80", fmt(r.hitAt5()), r.hitAt5() >= 0.80));
        sb.append(row("答案正确率 ≥ 0.60", fmt(r.answerAccuracy()), r.answerAccuracy() >= 0.60));
        sb.append(row("引用命中率 100%", fmt(r.citationVerified()), r.citationVerified() >= 0.999));
        sb.append(row("平均响应 < 8s", Math.round(r.avgLatencyMs()) + " ms", r.avgLatencyMs() < 8000));
        sb.append(row("单次成本 < 0.01 元", String.format(Locale.ROOT, "%.6f", r.avgCost()),
                r.avgCost() < 0.01));
        sb.append("\n> 「切分边界正确率 ≥95%」「引用人工抽查 10 条」这两项必须人工做，"
                + "脚本判不了，别在报告里假装达标。\n\n");

        sb.append("## 3. 逐题明细\n\n");
        sb.append("| # | 类别 | 问题 | Hit@5 | gold来源 | 命中条款 | 引用数 | 正确 | 降级 | 延迟ms | 答案（截断） |\n");
        sb.append("|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (CaseResult c : r.cases()) {
            sb.append("| ").append(c.id())
                    .append(" | ").append(c.category())
                    .append(" | ").append(escape(c.question(), 40))
                    .append(" | ").append(c.hit() == null ? "-" : (c.hit() ? "✅" : "❌"))
                    .append(" | ").append(c.goldMode())
                    .append(" | ").append(c.retrievedIds())
                    .append(" | ").append(c.citationCount())
                    .append(" | ").append(c.answerOk() ? "✅" : "❌")
                    .append(" | ").append(c.degraded() ? "是" : "")
                    .append(" | ").append(c.latencyMs())
                    .append(" | ").append(escape(c.answer(), 90))
                    .append(" |\n");
        }
        sb.append("\n");

        sb.append("## 4. 口径说明（看数字前先看这段）\n\n");
        sb.append("1. **Hit@5** 的分母是 ").append(r.hitSample())
                .append(" 题（不是 ").append(r.total()).append(" 题）：gold 无法解析的题不进分母，"
                        + "宁可不报也不虚报。\n");
        if (r.keywordProxyCount() > 0) {
            sb.append("2. 其中 **").append(r.keywordProxyCount())
                    .append(" 题**的 gold 是「关键词代理」（top-5 召回内容里包含答案关键词即算命中），"
                            + "口径偏宽松。补上 `gold_clause_ids` 后这组数字才算严格。\n");
        }
        sb.append("3. **引用校验通过率恒为 100%** 是设计结果不是运气：不合格的引用在返回前就被丢掉了。"
                + "真正该看的是「降级率」——它才反映模型有多经常交不出可溯源答案。\n");
        sb.append("4. **答案正确率是自动判定**：按 `must_contain` / `must_not_contain` 匹配，"
                + "不理解同义改写。它是筛子不是裁判，最终以人工复核为准。\n");
        if ("stub".equals(r.llmMode()) || "stub".equals(r.embeddingMode())) {
            sb.append("5. ⚠ **本次跑在经济模式（stub）下**：LLM 或 Embedding 是无 Key 的确定性假实现，"
                    + "链路是通的，指标是假的，不能写进简历或任何结论。\n");
        }

        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
            log.info("评测报告已写入 {}", file.toAbsolutePath());
        } catch (IOException e) {
            log.error("评测报告写入失败：{}", e.getMessage());
        }
    }

    private void writeCsv(EvalReport r) {
        Path file = Path.of(props.getEval().getOutputJson()).resolveSibling("details.csv");
        StringBuilder sb = new StringBuilder();
        sb.append("id,category,question,hit,gold_mode,gold_ids,retrieved_ids,citations,answer_ok,degraded,latency_ms,cost,answer\n");
        for (CaseResult c : r.cases()) {
            sb.append(c.id()).append(',')
                    .append(csv(c.category())).append(',')
                    .append(csv(c.question())).append(',')
                    .append(c.hit() == null ? "" : c.hit()).append(',')
                    .append(c.goldMode()).append(',')
                    .append(csv(String.valueOf(c.goldIds()))).append(',')
                    .append(csv(String.valueOf(c.retrievedIds()))).append(',')
                    .append(c.citationCount()).append(',')
                    .append(c.answerOk()).append(',')
                    .append(c.degraded()).append(',')
                    .append(c.latencyMs()).append(',')
                    .append(String.format(Locale.ROOT, "%.6f", c.cost())).append(',')
                    .append(csv(c.answer())).append('\n');
        }
        writeQuietly(file, sb.toString());
    }

    private void writeJson(EvalReport r) {
        try {
            writeQuietly(Path.of(props.getEval().getOutputJson()),
                    mapper.writerWithDefaultPrettyPrinter().writeValueAsString(r));
        } catch (IOException e) {
            log.warn("评测 JSON 序列化失败：{}", e.getMessage());
        }
    }

    private static String metric(String name, double value, String target, boolean pass) {
        return "| " + name + " | " + fmt(value) + " | " + target + " | " + (pass ? "✅ 达标" : "❌ 未达标") + " |\n";
    }

    private static String row(String name, String value, boolean pass) {
        return "| " + name + " | " + value + " | " + (pass ? "✅" : "❌") + " |\n";
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private static String escape(String s, int max) {
        if (s == null) {
            return "";
        }
        String oneLine = s.replaceAll("\\s+", " ").replace("|", "\\|");
        return oneLine.length() > max ? oneLine.substring(0, max) + "…" : oneLine;
    }

    private static String csv(String s) {
        if (s == null) {
            return "";
        }
        String one = s.replaceAll("\\s+", " ");
        if (one.contains(",") || one.contains("\"")) {
            return "\"" + one.replace("\"", "\"\"") + "\"";
        }
        return one;
    }

    private static void writeQuietly(Path file, String content) {
        try {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            log.warn("写入 {} 失败：{}", file, e.getMessage());
        }
    }
}
