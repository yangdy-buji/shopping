package com.yuanyuan.chat.domain;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 给模型之前把联系方式换成占位符（设计 22-B2B 贸易站 §7.2）：邮箱、电话、卡号、社交账号 → {@code [EMAIL_1]}、{@code [PHONE_1]}、{@code [CARD_1]}、
 * {@code [CONTACT_1]}，输出里再还原。一次调用一个实例：同一个值占位符相同。
 *
 * <p>电话按“带国际区号、带分隔格式、或前面写明是电话”识别；连续纯数字（HS 编码、数量）不算，唯一例外是 11 位的中国手机号。识别范围不小于网关的
 * {@code PiiGuard} CONVERSATION 模式，否则整轮会被网关拦下。不替换街道地址与姓名（隐私页已说明）。
 */
public final class ChatPiiScrubber {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\[((?:EMAIL|PHONE|CARD|CONTACT)_\\d+)]");

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+\\-]+[@＠][A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");

    private static final Pattern CARD = Pattern.compile("(?<![\\d-])(?:\\d[ -]?){12,18}\\d(?![\\d-])");

    /** 写明是电话或即时通讯号码的数字：标签后紧跟（可带冒号），至少 6 位数字。 */
    private static final Pattern LABELLED_PHONE = Pattern.compile(
            "(?i)((?:\\b(?:phone|tel|telephone|mobile|cell|whats ?app|call me at|text me at)|电话|手机|手机号|致电|联系电话)"
                    + "\\s*(?:no\\.?|number|号码?|is|是)?\\s*[:：]?\\s*)(\\+?\\d[\\d ().-]{4,20}\\d)");

    private static final Pattern HANDLE = Pattern.compile(
            "(?i)((?:\\b(?:we ?chat|weixin|whats ?app|skype|telegram|line id|qq)|微信|企业微信)\\s*(?:id|号码?|no\\.?)?\\s*(?:[:：]|是|is)\\s*)"
                    + "([A-Za-z0-9_][A-Za-z0-9_\\-+.]{4,31})");

    private static final Pattern INTL_PHONE = Pattern.compile("(?<![\\w])\\+\\d[\\d ().-]{6,22}\\d(?![\\w])");

    private static final Pattern US_PHONE = Pattern.compile(
            "(?<![\\w])(?:\\+?1[ .-]?)?(?:\\(\\d{3}\\)[ .-]?\\d{3}[ .-]?\\d{4}|\\d{3}[ .-]\\d{3}[ .-]\\d{4})(?![\\w])");

    /** 3-4-4 分组的手机号、0 开头带分隔的区号座机。 */
    private static final Pattern GROUPED_PHONE = Pattern.compile("(?<![\\w.,-])(?:1[3-9]\\d[ -]\\d{4}[ -]\\d{4}"
            + "|\\(?0\\d{1,3}\\)?[ -]\\d{3,4}[ -]?\\d{4})(?![\\w]|[.,-]\\d)");

    private static final Pattern CN_MOBILE = Pattern.compile("(?<![\\w.,-])1[3-9]\\d{9}(?![\\w]|[.,-]\\d)");

    private static final int MAX_PASSES = 4;

    private final Map<String, String> placeholders = new HashMap<>();
    private final Map<String, String> originals = new LinkedHashMap<>();
    private final Map<String, Integer> counters = new HashMap<>();

    public String scrub(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        // 原文里自带的同形文字不是占位符，改掉免得还原时张冠李戴
        String s = PLACEHOLDER.matcher(text).replaceAll("($1)");
        // 换掉一处之后紧挨着的可能才露出来（前面不再是数字），再来一遍直到不变
        for (int pass = 0; pass < MAX_PASSES; pass++) {
            String next = pass(s);
            if (next.equals(s)) {
                break;
            }
            s = next;
        }
        return s;
    }

    private String pass(String text) {
        String s = replace(text, EMAIL, 0, "EMAIL", v -> true);
        s = replace(s, CARD, 0, "CARD", ChatPiiScrubber::containsCard);
        s = replace(s, LABELLED_PHONE, 2, "PHONE", v -> digits(v) >= 6);
        s = replace(s, INTL_PHONE, 0, "PHONE", v -> digits(v) >= 8 && digits(v) <= 15);
        s = replace(s, US_PHONE, 0, "PHONE", v -> true);
        s = replace(s, GROUPED_PHONE, 0, "PHONE", v -> true);
        s = replace(s, CN_MOBILE, 0, "PHONE", v -> true);
        return replace(s, HANDLE, 2, "CONTACT", v -> true);
    }

    /** 占位符换回原文；不认识的占位符原样留着。 */
    public String restore(String text) {
        if (text == null || text.indexOf('[') < 0) {
            return text;
        }
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement(originals.getOrDefault(m.group(), m.group())));
        }
        return m.appendTail(sb).toString();
    }

    /** 译文里的占位符与原文里的完全一致（种类与次数）。 */
    public static boolean samePlaceholders(String source, String output) {
        return count(source).equals(count(output));
    }

    private static Map<String, Integer> count(String text) {
        Map<String, Integer> out = new HashMap<>();
        Matcher m = PLACEHOLDER.matcher(text);
        while (m.find()) {
            out.merge(m.group(), 1, Integer::sum);
        }
        return out;
    }

    private String replace(String s, Pattern p, int group, String kind, Predicate<String> accept) {
        Matcher m = p.matcher(s);
        StringBuilder sb = new StringBuilder();
        int from = 0;
        while (m.find()) {
            String value = m.group(group);
            if (!accept.test(value)) {
                continue;
            }
            sb.append(s, from, m.start(group)).append(placeholder(kind, value));
            from = m.end(group);
        }
        return from == 0 ? s : sb.append(s, from, s.length()).toString();
    }

    private String placeholder(String kind, String value) {
        return placeholders.computeIfAbsent(kind + value, k -> {
            String ph = "[" + kind + "_" + counters.merge(kind, 1, Integer::sum) + "]";
            originals.put(ph, value);
            return ph;
        });
    }

    private static int digits(String v) {
        return (int) v.chars().filter(c -> c >= '0' && c <= '9').count();
    }

    private static boolean containsCard(String value) {
        String d = value.replaceAll("\\D", "");
        for (int len = Math.min(19, d.length()); len >= 13; len--) {
            if (luhn(d.substring(0, len))) {
                return true;
            }
        }
        return false;
    }

    private static boolean luhn(String digits) {
        int sum = 0;
        boolean alt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int n = digits.charAt(i) - '0';
            if (alt) {
                n *= 2;
                if (n > 9) {
                    n -= 9;
                }
            }
            sum += n;
            alt = !alt;
        }
        return sum % 10 == 0;
    }
}
