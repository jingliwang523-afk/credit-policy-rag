package com.wjl.rag.retrieve;

import com.wjl.rag.infra.TextNormalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 中文/英文混排的轻量分词，专为 BM25 设计。
 *
 * <p>为什么不接 PG 的中文全文检索：{@code to_tsvector} 对中文不切词（要装
 * zhparser/pg_jieba 扩展），{@code pg_bigm}/{@code pg_trgm} 又要额外装扩展。
 * 本项目语料只有几百条，<b>在内存里用「字符 bigram」做 BM25</b> 更简单、可控，
 * 而且每一行都能在面试里讲清原理。
 *
 * <p>为什么是 bigram 而不是单字：中文里「登记」是一个词，单字切分会把
 * 「登记」「登记簿」「注销登记」混为一谈；bigram 能保住大部分词边界，且不需要词典。
 *
 * <p>规则：
 * <ul>
 *   <li>连续中文段 → 所有相邻 bigram（长度为 1 的段保留单字）；</li>
 *   <li>连续字母数字 → 整段一个词元（「PDF」「2024」）；</li>
 *   <li>标点与空白 → 丢弃。</li>
 * </ul>
 * 分词前先过 {@link TextNormalizer#compact}：去空白、NFKC、修康熙部首，
 * 保证与 F5 引用校验、F3 向量用的是同一套归一化口径。
 */
public final class Bm25Tokenizer {

    private Bm25Tokenizer() {
    }

    public static List<String> tokenize(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        String s = TextNormalizer.compact(text).toLowerCase(Locale.ROOT);
        List<String> tokens = new ArrayList<>(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (isCjk(c)) {
                int start = i;
                while (i < s.length() && isCjk(s.charAt(i))) {
                    i++;
                }
                if (i - start == 1) {
                    tokens.add(s.substring(start, i));
                } else {
                    for (int k = start; k + 1 < i; k++) {
                        tokens.add(s.substring(k, k + 2));
                    }
                }
            } else if (Character.isLetterOrDigit(c)) {
                int start = i;
                while (i < s.length() && Character.isLetterOrDigit(s.charAt(i)) && !isCjk(s.charAt(i))) {
                    i++;
                }
                tokens.add(s.substring(start, i));
            } else {
                i++;
            }
        }
        return tokens;
    }

    private static boolean isCjk(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3400 && c <= 0x4DBF);
    }
}
