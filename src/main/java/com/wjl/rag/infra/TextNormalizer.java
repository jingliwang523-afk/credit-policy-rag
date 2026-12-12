package com.wjl.rag.infra;

import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * 文本归一 —— F5 引用校验的地基。
 *
 * <p>为什么需要归一：PDF 抽出来的文本和模型「逐字引用」的文本，在肉眼看来一样，
 * 但字节层面常差在：行内换行、全角空格 U+3000、全角百分号 ％，零宽字符、
 * 全角括号与数字。严格 === 比较必然误杀，所以统一归一后再做子串判断。
 *
 * <p>归一是对称的：原文和 quote 都过同一个函数，因此不会「放过」真正的编造。
 */
public final class TextNormalizer {

    /** 零宽 / 软连字符：肉眼不可见，会破坏子串匹配 */
    private static final Pattern INVISIBLE = Pattern.compile("[\\u200B-\\u200F\\u2060\\uFEFF\\u00AD]");
    /** 所有空白（含全角空格 U+3000、不换行空格 U+00A0） */
    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\u3000\\u00A0]+");
    /** 括号码：PDF 里常见「（一）」也写成「(一)」 */
    private static final Pattern BRACKET = Pattern.compile("[（(]\\s*([一二三四五六七八九十百]{1,4})\\s*[)）]");

    private TextNormalizer() {
    }

    /**
     * 引用校验专用：NFKC 归一 + 去不可见字符 + 去全部空白。
     * NFKC 会把 ％→%、１２３→123、（）→()，两边同时归一，等价判断不受影响。
     */
    public static String compact(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String s = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        s = INVISIBLE.matcher(s).replaceAll("");
        s = WHITESPACE.matcher(s).replaceAll("");
        return s;
    }

    /**
     * 修 PDF 的「康熙部首 / 兼容汉字」陷阱。
     *
     * <p>这不是理论问题：macOS 的 CoreText、以及不少 Windows 打印驱动导出的 PDF，
     * 会把「第一条」写成「第⼀条」——后者的「⼀」是 U+2F00 KANGXI RADICAL ONE，
     * 不是 U+4E00「一」。两者肉眼完全一样，码点不同，于是所有 {@code ^第[一二三…]+条}
     * 的正则全部失配，切出来的条款块为零。
     *
     * <p>只用 NFKC 修这两段区间（CJK 部首补充、康熙部首、CJK 兼容汉字），
     * <b>不动</b>中文标点区间——全角逗号句号保持原样，存进库里的还是正确的中文排版。
     */
    public static String fixCjkCompatibility(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        StringBuilder sb = null;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean suspect = (c >= 0x2E80 && c <= 0x2FDF) // CJK 部首补充 + 康熙部首
                    || (c >= 0xF900 && c <= 0xFAFF);      // CJK 兼容汉字
            if (!suspect) {
                if (sb != null) {
                    sb.append(c);
                }
                continue;
            }
            String fixed = Normalizer.normalize(String.valueOf(c), Normalizer.Form.NFKC);
            if (sb == null) {
                sb = new StringBuilder(raw.length());
                sb.append(raw, 0, i);
            }
            sb.append(fixed);
        }
        return sb == null ? raw : sb.toString();
    }

    /** 正文清洗：修兼容汉字、去不可见字符、压缩空白，但保留中文标点与单空格。 */
    public static String cleanLine(String raw) {
        if (raw == null) {
            return "";
        }
        String s = fixCjkCompatibility(raw);
        s = INVISIBLE.matcher(s).replaceAll("");
        s = s.replace('\u00A0', ' ').replace('\u3000', ' ');
        return s.trim();
    }

    /** 合并多行 → 一段：中文直接接上（PDF 断行不该留空格），西文之间保留一个空格。 */
    public static String joinLines(Iterable<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String raw : lines) {
            String line = cleanLine(raw);
            if (line.isEmpty()) {
                continue;
            }
            if (sb.length() > 0) {
                char prev = sb.charAt(sb.length() - 1);
                char next = line.charAt(0);
                if (needsSpace(prev, next)) {
                    sb.append(' ');
                }
            }
            sb.append(line);
        }
        return sb.toString();
    }

    private static boolean needsSpace(char prev, char next) {
        boolean prevCjk = isCjk(prev);
        boolean nextCjk = isCjk(next);
        if (prevCjk || nextCjk) {
            return false;
        }
        return !(isPunct(prev) || isPunct(next));
    }

    private static boolean isCjk(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF)
                || (c >= 0x3400 && c <= 0x4DBF)
                || (c >= 0x3000 && c <= 0x303F)
                || (c >= 0xFF00 && c <= 0xFFEF);
    }

    private static boolean isPunct(char c) {
        return ",.;:!?%)]}".indexOf(c) >= 0;
    }

    /** 条号归一：去掉一切空白，把「第 三十 条」→「第三十条」，顺带修康熙部首。 */
    public static String articleKey(String raw) {
        if (raw == null) {
            return "";
        }
        return WHITESPACE.matcher(fixCjkCompatibility(raw)).replaceAll("").trim();
    }

    /** 括号码归一：「（一）」和「(一)」视为同一项。 */
    public static String itemKey(String raw) {
        if (raw == null) {
            return "";
        }
        String s = WHITESPACE.matcher(fixCjkCompatibility(raw)).replaceAll("");
        return BRACKET.matcher(s).replaceAll("($1)");
    }
}
