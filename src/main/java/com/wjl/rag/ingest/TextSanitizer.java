package com.wjl.rag.ingest;

import com.wjl.rag.infra.TextNormalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * F1 的文本清洗：页码、页眉页脚、目录行。
 *
 * <p>验收标准是「文本中不包含页码、页眉」（PRD F1），所以这里做三件事：
 * <ol>
 *   <li><b>页码行</b>：单独成行的 1~4 位数字，或「第 3 页 共 5 页」「3/5」，整行丢弃。</li>
 *   <li><b>页眉页脚</b>：同一段文本在过半页面的首/尾出现 → 判为页眉页脚。用
 *       「数字归一成 #」后的文本做 key，这样「第 1 页」和「第 2 页」算同一个 key。</li>
 *   <li><b>目录</b>：带点线引导符 + 页码的行是目录项；一页里有 5 行以上目录项，
 *       整页判为目录页丢弃——目录混进正文会直接污染检索和引用。</li>
 * </ol>
 *
 * <p>只在「每页前 2 行 / 后 2 行」范围内做页眉页脚判定，避免误删正文里的重复短句
 * （比如「不得」）。
 */
@Component
public class TextSanitizer {

    private static final Logger log = LoggerFactory.getLogger(TextSanitizer.class);

    private static final Pattern PAGE_NUMBER = Pattern.compile(
            "^[\\s\\-—–_·.．:：()（）\\[\\]【】]*"
                    + "(第\\s*\\d{1,4}\\s*页(\\s*[/,，]?\\s*共\\s*\\d{1,4}\\s*页)?"
                    + "|\\d{1,4}\\s*[/／]\\s*\\d{1,4}"
                    + "|\\d{1,4})"
                    + "[\\s\\-—–_·.．:：()（）\\[\\]【】]*$");

    /** 目录项：至少 3 个点线引导符 + 结尾页码 */
    private static final Pattern TOC_ENTRY = Pattern.compile(".*[.．·…]{3,}\\s*\\d{1,4}\\s*$");

    private static final Pattern TOC_TITLE = Pattern.compile("^\\s*目\\s*录\\s*$");

    /* ------------------------------------------------------------------
       浏览器「打印成 PDF」的三类垃圾。真实语料里全都踩到了：
       把制度网页 Ctrl+P 存成 PDF，会在每页首尾留下打印页眉、页脚 URL 和网站版权。
       这些行不是页码（页码有独立规则），靠「重复」也删不掉——页脚每页的 N/M 不同，
       而页眉那一行长过 60 字，会绕过页眉长度阈值。
       不显式清掉，它们会粘在每页最后一条的末尾，直接把引用文本污染掉。
       ------------------------------------------------------------------ */

    /** Chrome 打印页眉：{@code 2026/12/12 22:59 银监会关于印发…的通知} */
    private static final Pattern PRINT_HEADER = Pattern.compile("^\\d{4}[/-]\\d{1,2}[/-]\\d{1,2}\\s+\\d{1,2}:\\d{2}");

    /** 打印页脚 URL：{@code https://www.xxx.gov.cn/art/… 3/5} */
    private static final Pattern PRINT_FOOTER_URL = Pattern.compile("^https?://\\S+");

    /** 网页残留：版权、备案号、导航、单独一根竖线 */
    private static final Pattern WEB_JUNK = Pattern.compile(
            "^[（(]?\\s*(版权所有|备案号|关于我们|网站地图|网站首页|主办单位|技术支持|扫一扫|分享到|信息来源).*");

    private static final Pattern LONE_SEPARATOR = Pattern.compile("^[|｜丨/\\\\]+$");

    /** 每页取首尾各几行参与页眉页脚判定 */
    private static final int EDGE_LINES = 2;

    /** 少于该行数的页面不参与页眉页脚判定（首尾窗口会把整页都盖住） */
    private static final int MIN_LINES_FOR_EDGE = 5;

    /** 页眉页脚一定是短行；超过该长度的重复行不删 */
    private static final int MAX_EDGE_LINE_CHARS = 60;

    public record Result(List<RawLine> lines, int dropped, int tableLines) {
    }

    public Result sanitize(List<RawLine> input, int pageCount) {
        int dropped = 0;

        // 1) 整页目录判定：必须在按行剔除之前统计，否则目录项已被删光，永远统计不到
        Map<Integer, Integer> tocHits = new HashMap<>();
        for (RawLine line : input) {
            if (!line.table() && TOC_ENTRY.matcher(line.text()).matches()) {
                tocHits.merge(line.page(), 1, Integer::sum);
            }
        }
        Set<Integer> tocPages = new LinkedHashSet<>();
        tocHits.forEach((page, hits) -> {
            if (hits >= 5) {
                tocPages.add(page);
            }
        });

        // 2) 行级清洗：页码、目录标题、目录项、目录页整页
        List<RawLine> stage1 = new ArrayList<>(input.size());
        for (RawLine line : input) {
            if (line.table()) {
                stage1.add(line);
                continue;
            }
            if (tocPages.contains(line.page())) {
                dropped++;
                continue;
            }
            String t = line.text();
            if (PAGE_NUMBER.matcher(t).matches() || TOC_TITLE.matcher(t).matches()
                    || TOC_ENTRY.matcher(t).matches()
                    || PRINT_HEADER.matcher(t).find()
                    || PRINT_FOOTER_URL.matcher(t).find()
                    || WEB_JUNK.matcher(t).find()
                    || LONE_SEPARATOR.matcher(t).matches()) {
                dropped++;
                continue;
            }
            stage1.add(line);
        }
        if (!tocPages.isEmpty()) {
            log.info("识别出目录页，整页丢弃：{}", tocPages);
        }

        // 3) 页眉页脚：重复出现的首尾行
        List<RawLine> stage2 = stage1;
        Map<Integer, List<RawLine>> byPage = groupByPage(stage2);
        Map<String, Set<Integer>> keyPages = new HashMap<>();
        for (Map.Entry<Integer, List<RawLine>> entry : byPage.entrySet()) {
            List<RawLine> pageLines = entry.getValue();
            int n = pageLines.size();
            // 行数太少的页面没有可靠的「首尾」，不参与页眉页脚判定，避免误删正文
            if (n < MIN_LINES_FOR_EDGE) {
                continue;
            }
            Set<String> seenOnPage = new LinkedHashSet<>();
            for (int i = 0; i < n; i++) {
                boolean edge = i < EDGE_LINES || i >= n - EDGE_LINES;
                if (!edge) {
                    continue;
                }
                RawLine line = pageLines.get(i);
                if (line.table()) {
                    continue;
                }
                String key = headerKey(line.text());
                // 页眉页脚一定是短行；长段落的重复交给业务判断，不在这里删
                if (key.length() < 3 || key.length() > MAX_EDGE_LINE_CHARS) {
                    continue;
                }
                if (seenOnPage.add(key)) {
                    keyPages.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(entry.getKey());
                }
            }
        }

        int threshold = Math.max(2, (int) Math.ceil(pageCount * 0.5));
        Set<String> repeated = new LinkedHashSet<>();
        keyPages.forEach((key, pages) -> {
            if (pages.size() >= threshold) {
                repeated.add(key);
            }
        });

        List<RawLine> out = new ArrayList<>(stage2.size());
        Map<Integer, List<RawLine>> pages = groupByPage(stage2);
        for (Map.Entry<Integer, List<RawLine>> entry : pages.entrySet()) {
            List<RawLine> pageLines = entry.getValue();
            int n = pageLines.size();
            for (int i = 0; i < n; i++) {
                RawLine line = pageLines.get(i);
                boolean edge = i < EDGE_LINES || i >= n - EDGE_LINES;
                if (!line.table() && edge && repeated.contains(headerKey(line.text()))) {
                    dropped++;
                    continue;
                }
                out.add(line);
            }
        }

        if (!repeated.isEmpty()) {
            log.info("识别并丢弃重复页眉页脚 {} 种", repeated.size());
        }

        long tableLines = out.stream().filter(RawLine::table).count();
        return new Result(out, dropped, (int) tableLines);
    }

    /**
     * 重复判定用的 key。
     *
     * <p>这里<b>刻意不做数字归一</b>。早期版本把「第 3 页」→「第 # 页」，
     * 结果「第2条 这是第2条的正文内容」和「第3条 这是第3条的正文内容」也撞成一个 key，
     * 导致整页正文被当页眉删掉——页码的变体已经由 {@link #PAGE_NUMBER} 单独处理，
     * 重复判定就该老老实实比原串。
     */
    private static String headerKey(String text) {
        return TextNormalizer.compact(text);
    }

    private static Map<Integer, List<RawLine>> groupByPage(List<RawLine> lines) {
        Map<Integer, List<RawLine>> map = new java.util.TreeMap<>();
        for (RawLine line : lines) {
            map.computeIfAbsent(line.page(), k -> new ArrayList<>()).add(line);
        }
        return map;
    }
}
