package com.wjl.rag.query;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 时间意图抽取：把「2019年怎么规定的」「去年的制度」翻译成参考日。
 *
 * <p>为什么必须有这一层：{@code as_of} 如果只能由调用方传，那用户直接打字问
 * 「2019年流动资金贷款期限是多少」时，系统会拿 2024 年的办法去答，而且一个字都不提示年份错了——
 * 这是比「答不对」更危险的「答错年代还很自信」。
 *
 * <p>为什么先做规则而不是直接上 LLM：
 * <ul>
 *   <li>规则零成本、零延迟、可单测、结果可解释（能说出是哪个词触发的）；</li>
 *   <li>中文制度问答里的时间表达高度集中：四位数年份 + 几个相对词，规则能覆盖大部分；</li>
 *   <li>LLM 抽取会多一次调用（几百毫秒 + 成本），而且可能编出一个不存在的年份。</li>
 * </ul>
 * 先上规则，用真实日志统计漏抽率，再决定要不要加 LLM 兜底——这比一上来就调模型更划算。
 *
 * <p>两个刻意的判定：
 * <ol>
 *   <li><b>「2019年」取该年 12-31 为参考日</b>，不取 1-1。因为「2019年的规定」通常指
 *       「2019 年当时有效的版本」，取年末能选中年内最后生效的那一版；
 *       取年初会把年中生效的新规漏掉。</li>
 *   <li><b>只认四位年份，不认「三年」</b>。否则「期限不超过三年」会被误判成时间意图——
 *       这是最容易踩的坑。</li>
 * </ol>
 */
@Component
public class TimeIntentExtractor {

    private static final Logger log = LoggerFactory.getLogger(TimeIntentExtractor.class);
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    /** 四位数年份，可带月份：2019年、2019年3月、2019 年 03 月 */
    private static final Pattern ABSOLUTE_YEAR = Pattern.compile(
            "((?:19|20)\\d{2})\\s*年(?:\\s*(\\d{1,2})\\s*月)?");

    /** 「三年前」「3年前」 */
    private static final Pattern YEARS_AGO = Pattern.compile(
            "([一二三四五六七八九十两]{1,3}|\\d{1,2})\\s*年前");

    private static final Pattern LAST_YEAR = Pattern.compile("去年");
    private static final Pattern TWO_YEARS_AGO = Pattern.compile("前年");
    private static final Pattern THIS_YEAR = Pattern.compile("今年");
    private static final Pattern NOW = Pattern.compile("现行|当前|目前|现在|如今");

    /**
     * 制度/政策语境词。年份必须和这些词同现，才被认为是在问「某年当时的制度」，
     * 否则「2023年逾期记录」这种只是在陈述一个年份，不能触发历史版本检索。
     */
    private static final Pattern POLICY_CONTEXT = Pattern.compile(
            "规定|办法|政策|标准|施行|当时|制度|指引|通知|细则|条例|规则|生效|废止|修订|版本|监管|要求|适用");

    /** 版本词：不是日期，不能当时间处理，但要说清楚「本期不支持」 */
    private static final Pattern VERSION_WORD = Pattern.compile(
            "上一版|上一版本|旧版|老版|旧办法|原办法|修订前|废止前|被废止|历史版本");

    /** Map.of 最多 10 对，这里 11 个，用静态块初始化的 HashMap */
    private static final Map<Character, Integer> CN_DIGITS = new java.util.HashMap<>();

    static {
        CN_DIGITS.put('一', 1);
        CN_DIGITS.put('二', 2);
        CN_DIGITS.put('两', 2);
        CN_DIGITS.put('三', 3);
        CN_DIGITS.put('四', 4);
        CN_DIGITS.put('五', 5);
        CN_DIGITS.put('六', 6);
        CN_DIGITS.put('七', 7);
        CN_DIGITS.put('八', 8);
        CN_DIGITS.put('九', 9);
        CN_DIGITS.put('十', 10);
    }

    public TimeIntent extract(String question, LocalDate today) {
        if (question == null || question.isBlank()) {
            return TimeIntent.none();
        }
        boolean versionKeyword = VERSION_WORD.matcher(question).find();

        // 1) 绝对年份：先收集全部（用于歧义判断），再挑第一个「像时间状语」的
        Set<Integer> years = new LinkedHashSet<>();
        Matcher abs = ABSOLUTE_YEAR.matcher(question);
        String evidence = null;
        Integer firstYear = null;
        Integer firstMonth = null;
        while (abs.find()) {
            int y = Integer.parseInt(abs.group(1));
            years.add(y);
            if (firstYear == null && isTimeReference(question, abs.end())) {
                firstYear = y;
                firstMonth = abs.group(2) == null ? null : Integer.parseInt(abs.group(2));
                evidence = abs.group();
            }
        }
        if (firstYear != null) {
            LocalDate asOf = firstMonth == null ? endOfYear(firstYear) : endOfMonth(firstYear, firstMonth);
            boolean ambiguous = years.size() > 1;
            if (ambiguous) {
                log.debug("问题中出现多个年份 {}，按 {} 处理：{}", years, firstYear, question);
            }
            return new TimeIntent(asOf, TimeIntent.Source.RULE, evidence, ambiguous, versionKeyword);
        }

        // 2) 相对年份
        Matcher ago = YEARS_AGO.matcher(question);
        if (ago.find()) {
            Integer n = toNumber(ago.group(1));
            if (n != null && n > 0) {
                return new TimeIntent(endOfYear(today.minusYears(n).getYear()),
                        TimeIntent.Source.RULE, ago.group(), false, versionKeyword);
            }
        }
        if (TWO_YEARS_AGO.matcher(question).find()) {
            return new TimeIntent(endOfYear(today.minusYears(2).getYear()),
                    TimeIntent.Source.RULE, "前年", false, versionKeyword);
        }
        if (LAST_YEAR.matcher(question).find()) {
            return new TimeIntent(endOfYear(today.minusYears(1).getYear()),
                    TimeIntent.Source.RULE, "去年", false, versionKeyword);
        }
        if (THIS_YEAR.matcher(question).find()) {
            return new TimeIntent(endOfYear(today.getYear()), TimeIntent.Source.RULE, "今年", false, versionKeyword);
        }
        if (NOW.matcher(question).find()) {
            return new TimeIntent(today, TimeIntent.Source.RULE, "现行/当前", false, versionKeyword);
        }

        // 3) 没抽到时间，但提到了版本词——要能告诉用户「这类问题现在不支持」，不能装没看见
        if (versionKeyword) {
            Matcher m = VERSION_WORD.matcher(question);
            if (m.find()) {
                return new TimeIntent(null, TimeIntent.Source.NONE, m.group(), false, true);
            }
        }
        return TimeIntent.none();
    }

    /**
     * 年份要算「时间意图」，必须要么后面紧跟停顿/句末（独立的时间状语），
     * 要么后面一小段出现制度语境词，要么是「相比/对比/和/与」这种比较表达式。
     *
     * <p>为什么：不加这个校验时「2023年逾期记录会影响授信吗」会被当成
     * 「查 2023 年有效的制度」——年份只是被陈述的事实，不是检索时点。
     */
    private boolean isTimeReference(String question, int matchEnd) {
        if (matchEnd >= question.length()) {
            return true;
        }
        char next = question.charAt(matchEnd);
        if ("，,、；;：:？?！! \n".indexOf(next) >= 0) {
            return true;
        }
        String tail = question.substring(matchEnd, Math.min(question.length(), matchEnd + 15));
        if (POLICY_CONTEXT.matcher(tail).find()) {
            return true;
        }
        String cmp = question.substring(matchEnd, Math.min(question.length(), matchEnd + 2));
        return cmp.startsWith("相比") || cmp.startsWith("对比") || cmp.startsWith("和") || cmp.startsWith("与");
    }

    public LocalDate today() {
        return LocalDate.now(ZONE);
    }

    private static LocalDate endOfYear(int year) {
        return LocalDate.of(year, 12, 31);
    }

    private static LocalDate endOfMonth(int year, int month) {
        int m = Math.max(1, Math.min(12, month));
        return LocalDate.of(year, m, 1).withDayOfMonth(LocalDate.of(year, m, 1).lengthOfMonth());
    }

    /** 中文小数字转 int（三、十二、二十…），失败返回 null。只处理 1~99。 */
    static Integer toNumber(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim();
        if (s.chars().allMatch(Character::isDigit)) {
            return Integer.parseInt(s);
        }
        if (s.length() == 1) {
            return CN_DIGITS.get(s.charAt(0));
        }
        // 十二 / 二十 / 二十五
        int total = 0;
        int current = 0;
        for (char c : s.toCharArray()) {
            if (c == '十') {
                total += (current == 0 ? 1 : current) * 10;
                current = 0;
            } else {
                Integer d = CN_DIGITS.get(c);
                if (d == null) {
                    return null;
                }
                current = d;
            }
        }
        return total + current;
    }
}
