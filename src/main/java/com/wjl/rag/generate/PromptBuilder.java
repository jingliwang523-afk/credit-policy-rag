package com.wjl.rag.generate;

import com.wjl.rag.infra.RagProperties;
import com.wjl.rag.retrieve.RetrievedClause;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * F4 的拼装环节 —— 技术选型里「自己写、不用 QuestionAnswerAdvisor」的那一段。
 *
 * <p>三个刻意的设计：
 * <ul>
 *   <li><b>系统提示写死三条硬规则</b>，与 PRD F4 一一对应；规则 2（quote 逐字）是能被
 *       程序校验的，所以它值得写进 prompt，而「请不要编造」这种话不值得——那靠 F5 兜。</li>
 *   <li><b>条款带编号和出处</b>（{@code 【条款 215】《文件名》第三十条}），模型引用时直接抄
 *       clause_id，省得它算序号。</li>
 *   <li><b>上下文按字符数裁剪</b>：{@code max-context-chars} 控制成本上限，超了就丢尾部低分条款，
 *       而不是让请求超长报错。</li>
 * </ul>
 */
@Component
public class PromptBuilder {

    private static final String SYSTEM = """
            你是银行授信制度问答助手，服务对象是一线客户经理。
            你只能依据用户提供的条款作答，不得使用任何外部知识，不得推测。

            硬性规则：
            1. 每个结论都必须能落到给定条款上；没有条款依据就明确说没有，不要猜。
            2. citations[].quote 必须逐字摘自对应条款的原文，不得改写、概括、拼接或加省略号；
               quote 请取 15~60 个字的连续原文片段。
            3. citations[].clause_id 只能取给定条款的编号，不得引用未给出的条款。
            4. 若给定条款中没有能回答问题的内容，answer 固定为「知识库中未找到明确依据」，
               citations 返回空数组 []。
            5. answer 正文里不要出现任何内部编号或「条款+数字」的写法（例如「条款173」「依据215」）。
               提到出处请用《文件名》第X条 的形式，编号只允许出现在 citations[].clause_id 里。
            6. 只输出一个 json 对象，不要 markdown 代码块，不要任何解释性文字。

            输出 json 结构：
            {"answer":"...","citations":[{"clause_id":215,"quote":"..."}],"confidence":0.0}
            """;

    private final RagProperties props;

    public PromptBuilder(RagProperties props) {
        this.props = props;
    }

    public PromptParts build(String question, List<RetrievedClause> candidates) {
        return build(question, candidates, null);
    }

    /**
     * @param asOf 参考日。必须告诉模型「这批条款属于哪个时点」，否则用户问「2019年怎么规定」时，
     *             模型看到的条款不带任何年份信息，会无法确认这些就是当年的规定而拒答——
     *             实测踩过：条款正确进了 top-5，模型仍然回「未找到依据」。
     */
    public PromptParts build(String question, List<RetrievedClause> candidates, LocalDate asOf) {
        int budget = props.getPrompt().getMaxContextChars();
        List<RetrievedClause> used = new ArrayList<>();
        int usedChars = 0;
        for (RetrievedClause c : candidates) {
            int cost = (c.content() == null ? 0 : c.content().length())
                    + (c.parentContent() == null ? 0 : c.parentContent().length());
            // 至少留一条，否则模型完全没有依据可看
            if (!used.isEmpty() && usedChars + cost > budget) {
                break;
            }
            used.add(c);
            usedChars += cost;
        }

        StringBuilder sb = new StringBuilder(usedChars + 512);
        if (asOf != null) {
            sb.append("【作答时点】以下条款均为 ").append(asOf)
                    .append(" 这个时点有效的制度版本，请按该时点的规定回答。\n\n");
        }
        sb.append("【问题】\n").append(question).append("\n\n【可用条款】\n");
        for (RetrievedClause c : used) {
            sb.append("【条款 ").append(c.id()).append("】《")
                    .append(c.docTitle() == null ? "未知文件" : c.docTitle())
                    .append(c.docNo() == null || c.docNo().isBlank() ? "" : "（" + c.docNo() + "）")
                    .append("》 ")
                    .append(c.articleNo() == null ? "" : c.articleNo())
                    .append(c.table() ? "（表格）" : "")
                    .append('\n');
            if (c.hasParent()) {
                // 子项的前提（「有下列情形之一的……」）在父块里，必须一起给模型
                sb.append("【所属条前提】")
                        .append(c.parentContent())
                        .append("\n【本项】");
            }
            sb.append(c.content() == null ? "" : c.content())
                    .append("\n\n");
        }
        if (used.isEmpty()) {
            sb.append("（本次检索没有命中任何条款）\n");
        }
        return new PromptParts(SYSTEM, sb.toString(), used);
    }
}
