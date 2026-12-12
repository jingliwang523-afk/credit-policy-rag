package com.wjl.rag.ingest;

import com.wjl.rag.infra.TextNormalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * F2 条款级切分 —— 整个 MVP 里最影响下游质量的一步。
 *
 * <p>三条硬约束（PRD F2）：
 * <ul>
 *   <li>块内不能跨条，否则引用会指错；</li>
 *   <li>每块必须带 {@code article_no}；</li>
 *   <li>目录、附件标题不能混进正文（目录已在 TextSanitizer 处理）。</li>
 * </ul>
 *
 * <p>关键实现细节：条号正则要求「条」后面必须是行尾或分隔符（空白、、．：），
 * 不接受「第三十条规定……」这种行内引用。因为 PDF 断行后，正文里的
 * 「依照第三十条规定」可能正好落在行首，不加这条约束就会被误切一刀。
 *
 * <p>超长条（&gt; {@code max-chars}）按「（一）（二）」二次切分，子块保留
 * {@code parentIdx} 指向父块——引用仍然能回到条，溯源不断。
 */
@Component
public class ClauseSplitter {

    private static final Logger log = LoggerFactory.getLogger(ClauseSplitter.class);

    private static final String NUM = "[一二三四五六七八九十百零〇0-9]{1,8}";
    private static final String DELIM = "(?=$|[\\s\\u3000、.．:：,，])";

    private static final Pattern CHAPTER = Pattern.compile("^第\\s*(" + NUM + ")\\s*章" + DELIM);
    private static final Pattern SECTION = Pattern.compile("^第\\s*(" + NUM + ")\\s*节" + DELIM);
    private static final Pattern ARTICLE = Pattern.compile("^第\\s*(" + NUM + ")\\s*条" + DELIM);
    private static final Pattern ITEM = Pattern.compile("[（(]\\s*([一二三四五六七八九十]{1,3})\\s*[)）]");

    private record Draft(String chapter, String articleNo, String itemNo, String content, boolean table) {
    }

    public List<ClauseBlock> split(List<RawLine> lines, int maxChars, int minChars) {
        List<Draft> drafts = new ArrayList<>();
        State state = new State();

        for (RawLine line : lines) {
            String text = TextNormalizer.cleanLine(line.text());
            if (text.isEmpty()) {
                continue;
            }

            if (line.table()) {
                state.flush(drafts, minChars);
                // 表格块继承所在条的条号；如果它出现在任何条文之前（附件表格），条号留空
                drafts.add(new Draft(state.chapter, state.article, null, text, true));
                continue;
            }

            Matcher cm = CHAPTER.matcher(text);
            if (cm.find()) {
                state.flush(drafts, minChars);
                state.chapter = truncate(text, 128);
                state.article = null;
                continue;
            }

            Matcher sm = SECTION.matcher(text);
            if (sm.find()) {
                state.flush(drafts, minChars);
                String base = state.chapter == null ? "" : state.chapter + " ";
                state.chapter = truncate(base + text, 128);
                state.article = null;
                continue;
            }

            Matcher am = ARTICLE.matcher(text);
            if (am.find()) {
                state.flush(drafts, minChars);
                state.article = "第" + am.group(1) + "条";
                String rest = text.substring(am.end()).trim();
                if (!rest.isEmpty()) {
                    state.buf.add(rest);
                }
                continue;
            }

            if (state.article == null) {
                // 条文之前的封面、发文通知、前言：不入库，避免污染检索
                continue;
            }
            state.buf.add(text);
        }
        state.flush(drafts, minChars);

        if (drafts.stream().noneMatch(d -> !d.table)) {
            log.warn("未识别到任何「第X条」条文，按长度兜底切分（该文档可能是「一、（一）」体例）");
            drafts = fallbackSplit(lines, maxChars, minChars);
        }

        return assemble(drafts, maxChars);
    }

    /** 逐块拼接，并对超长条做（一）（二）二次切分，同时记录父块下标。 */
    private List<ClauseBlock> assemble(List<Draft> drafts, int maxChars) {
        List<ClauseBlock> out = new ArrayList<>();
        for (Draft d : drafts) {
            if (!d.table && d.content.length() > maxChars) {
                List<ClauseBlock> parts = splitOversize(d);
                if (parts.size() > 1) {
                    int base = out.size();
                    int parentIdx = -1;
                    int start = 0;
                    if (parts.get(0).itemNo() == null) {
                        out.add(parts.get(0));
                        parentIdx = base;
                        start = 1;
                    }
                    for (int i = start; i < parts.size(); i++) {
                        ClauseBlock p = parts.get(i);
                        out.add(new ClauseBlock(p.chapter(), p.articleNo(), p.itemNo(),
                                p.content(), false, parentIdx));
                    }
                    continue;
                }
            }
            out.add(new ClauseBlock(d.chapter, d.articleNo, null, d.content, d.table, -1));
        }
        return out;
    }

    /**
     * 超长条 → 前缀块 + 各项块。返回 size() == 1 表示没能拆（项数不足），调用方按原样处理。
     *
     * <p>子块 content 不含人工前缀，保持「原文可逐字引用」（F5 依赖这一点）。
     */
    private List<ClauseBlock> splitOversize(Draft d) {
        List<Integer> starts = new ArrayList<>();
        List<String> itemNos = new ArrayList<>();
        Matcher m = ITEM.matcher(d.content);
        while (m.find()) {
            starts.add(m.start());
            itemNos.add("（" + m.group(1) + "）");
        }
        if (starts.size() < 2) {
            return List.of(new ClauseBlock(d.chapter, d.articleNo, null, d.content, false, -1));
        }

        List<ClauseBlock> parts = new ArrayList<>();
        String prefix = d.content.substring(0, starts.get(0)).trim();
        if (prefix.length() >= 10) {
            parts.add(new ClauseBlock(d.chapter, d.articleNo, null, prefix, false, -1));
        }
        for (int i = 0; i < starts.size(); i++) {
            int end = (i + 1 < starts.size()) ? starts.get(i + 1) : d.content.length();
            String body = d.content.substring(starts.get(i), end).trim();
            if (body.length() < 6) {
                continue;
            }
            parts.add(new ClauseBlock(d.chapter, d.articleNo, itemNos.get(i), body, false, -1));
        }
        return parts;
    }

    /** 兜底：文档完全没有「第X条」时，按行聚合成 maxChars 大小的块，条号留空并告警。 */
    private List<Draft> fallbackSplit(List<RawLine> lines, int maxChars, int minChars) {
        List<Draft> drafts = new ArrayList<>();
        StringBuilder buf = new StringBuilder();
        String chapter = null;
        for (RawLine line : lines) {
            String text = TextNormalizer.cleanLine(line.text());
            if (text.isEmpty()) {
                continue;
            }
            if (buf.length() > 0 && buf.length() + text.length() > maxChars) {
                if (buf.length() >= minChars) {
                    drafts.add(new Draft(chapter, null, null, buf.toString(), false));
                }
                buf.setLength(0);
            }
            buf.append(text);
        }
        if (buf.length() >= minChars) {
            drafts.add(new Draft(chapter, null, null, buf.toString(), false));
        }
        return drafts;
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static final class State {
        private String chapter;
        private String article;
        private final List<String> buf = new ArrayList<>();

        private void flush(List<Draft> out, int minChars) {
            if (article != null && !buf.isEmpty()) {
                String content = TextNormalizer.joinLines(buf);
                if (content.length() >= minChars) {
                    out.add(new Draft(chapter, article, null, content, false));
                }
            }
            buf.clear();
        }
    }
}
