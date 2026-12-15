package com.wjl.rag.generate;

import com.wjl.rag.infra.RagProperties;
import com.wjl.rag.infra.TextNormalizer;
import com.wjl.rag.retrieve.RetrievedClause;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * F5 引用校验 —— 整个 MVP 里技术含量最高的一段。
 *
 * <p>它把「防幻觉」从 prompt 祈祷变成了程序保证：模型说「第三十条规定商用房抵押率不超过 60%」
 * 不够，必须同时给出 clause_id 和原文片段，<b>两条都对得上才放行</b>。
 *
 * <p>校验两条（PRD F5）：
 * <ol>
 *   <li>quote 归一后必须是某条候选条款原文的子串；</li>
 *   <li>clause_id 必须在本次 top-K 候选内。</li>
 * </ol>
 *
 * <p>我加了两条更严的：
 * <ul>
 *   <li><b>最短引文长度</b>：中文里「的」「不得」这种两三个字的串几乎必然命中原句，
 *       不设下限等于校验形同虚设（默认 6 字）；</li>
 *   <li><b>拒收空引文</b>：有 citation 但 quote 为空，同样视为不合格。</li>
 * </ul>
 *
 * <p>注意校验用的是「原文」而不是拼进 prompt 的带上下文文本：入库的 {@code content}
 * 是干净原文，embedding 时另行拼接上下文——两者分开，子串判断才可信。
 */
@Component
public class CitationValidator {

    private static final Logger log = LoggerFactory.getLogger(CitationValidator.class);

    private final RagProperties props;

    public CitationValidator(RagProperties props) {
        this.props = props;
    }

    public record Outcome(boolean ok, List<Citation> citations, List<String> issues) {
    }

    public Outcome validate(List<Citation> proposed, List<RetrievedClause> candidates) {
        Map<Long, RetrievedClause> byId = new LinkedHashMap<>();
        for (RetrievedClause c : candidates) {
            byId.put(c.id(), c);
        }

        List<Citation> kept = new ArrayList<>();
        List<String> issues = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        if (proposed == null) {
            return new Outcome(true, kept, issues);
        }

        int minQuote = Math.max(1, props.getCite().getMinQuoteChars());

        for (Citation citation : proposed) {
            if (citation == null) {
                continue;
            }
            RetrievedClause candidate = byId.get(citation.clauseId());
            if (candidate == null) {
                issues.add("引用了候选集之外的条款 clause_id=" + citation.clauseId());
                continue;
            }
            String quote = citation.quote() == null ? "" : citation.quote().trim();
            String normalizedQuote = TextNormalizer.compact(quote);
            if (normalizedQuote.isEmpty()) {
                issues.add("clause_id=" + citation.clauseId() + " 的 quote 为空");
                continue;
            }
            if (normalizedQuote.length() < minQuote) {
                issues.add("clause_id=" + citation.clauseId() + " 的 quote 过短（"
                        + normalizedQuote.length() + " < " + minQuote + " 字）");
                continue;
            }
            String haystack = TextNormalizer.compact(candidate.content());
            // 子项的「所属条前提」也在原文里（父块），引文出自它同样是可溯源的
            String parentHaystack = candidate.parentContent() == null
                    ? null : TextNormalizer.compact(candidate.parentContent());
            if (!haystack.contains(normalizedQuote)
                    && (parentHaystack == null || !parentHaystack.contains(normalizedQuote))) {
                issues.add("clause_id=" + citation.clauseId() + " 的 quote 不是原文子串：「"
                        + abbreviate(quote) + "」");
                continue;
            }
            if (!seen.add(candidate.id() + "|" + normalizedQuote)) {
                continue;
            }
            kept.add(new Citation(candidate.id(), candidate.docTitle(),
                    candidate.articleNo(), candidate.itemNo(), quote));
        }

        if (!issues.isEmpty()) {
            log.debug("引用校验未通过：{}", issues);
        }
        return new Outcome(issues.isEmpty(), kept, issues);
    }

    private static String abbreviate(String s) {
        return s.length() > 40 ? s.substring(0, 40) + "…" : s;
    }
}
