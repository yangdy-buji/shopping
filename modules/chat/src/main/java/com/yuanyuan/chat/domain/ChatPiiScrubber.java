package com.yuanyuan.chat.domain;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 给模型之前把联系方式换成占位符（设计 22-B2B 贸易站 §7.2）：邮箱、电话、卡号、社交账号 → {@code [EMAIL_1]}、{@code [PHONE_1]}、{@code [CARD_1]}、
 * {@code [CONTACT_1]}；给员工的总结与译文里再还原，给买家的回答一律换成泛称（{@link #generic}）。一次调用一个实例：同一个值占位符相同。
 *
 * <p>电话按“带国际区号、带分隔格式、或前面写明是电话”识别；连续纯数字（HS 编码、数量）不算，唯一例外是 11 位的中国手机号。识别范围不小于网关的
 * {@code PiiGuard} CONVERSATION 模式，否则整轮会被网关拦下。不替换街道地址与姓名（隐私页已说明）。
 */
public final class ChatPiiScrubber {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\[((?:EMAIL|PHONE|CARD|CONTACT)_\\d+)]");

    private static final Pattern EMAIL =
            Pattern.compile("[A-Za-z0-9._%+\\-]{1,64}@[A-Za-z0-9.。｡\\-]{1,253}[.。｡][A-Za-z]{2,24}");

    /** 带变音符号或非拉丁字母的邮箱。 */
    private static final Pattern INTL_EMAIL = Pattern.compile(
            "[\\p{L}\\p{N}._%+\\-]{1,64}@[\\p{L}\\p{N}\\-]{1,63}(?:[.。｡][\\p{L}\\p{N}\\-]{1,63}){0,4}[.。｡]\\p{L}{2,24}");

    private static final Pattern SPELLED_EMAIL = Pattern.compile(
            "(?i)(?<![\\w.])[a-z0-9._%+\\-]{1,64}\\s{0,2}[\\[({]?\\s{0,2}\\bat\\b\\s{0,2}[\\])}]?\\s{0,2}[a-z0-9\\-]{1,63}\\s{0,2}"
                    + "[\\[({]?\\s{0,2}\\bdot\\b\\s{0,2}[\\])}]?\\s{0,2}[a-z]{2,10}\\b");

    /** foo(at)bar.com：at 用括号括着、点照写。没有括号的 at 可能就是介词，不认。 */
    private static final Pattern BRACKET_AT_EMAIL = Pattern.compile(
            "(?i)(?<![\\w.])[a-z0-9._%+\\-]{1,64}\\s{0,2}[\\[({]\\s{0,2}at\\s{0,2}[\\])}]\\s{0,2}[a-z0-9\\-]{1,63}(?:[.。][a-z0-9\\-]{1,63}){0,3}[.。][a-z]{2,24}\\b");

    private static final Pattern CARD = Pattern.compile("(?<![\\d-])(?:\\d[ .-]?){12,18}\\d(?![\\d-])");

    /** 写明是电话或即时通讯号码的数字：标签后紧跟（可带冒号），至少 6 位数字。 */
    private static final Pattern LABELLED_PHONE = Pattern.compile(
            "(?i)((?:\\b(?:phone|tel|telephone|mobile|cell|whats ?app|call me at|text me at)|电话|手机|手机号|致电|联系电话)"
                    + "\\s{0,3}(?:no\\.?|number|号码?|is|是)?\\s{0,3}[:：]?\\s{0,3})(\\+?\\d[\\d ().-]{4,20}\\d)");

    private static final Pattern HANDLE = Pattern.compile(
            "(?i)((?:\\b(?:we ?chat|weixin|whats ?app|skype|telegram|line id|qq|vx|wx)|微信|企业微信|v信)\\s{0,3}(?:id|号码?|no\\.?)?\\s{0,3}(?:[:：]|是|is)\\s{0,3})"
                    + "([A-Za-z0-9_][A-Za-z0-9_\\-+.]{4,31})");

    /** 没写冒号：只认带数字或下划线的账号，免得把普通词当账号。 */
    private static final Pattern BARE_HANDLE = Pattern.compile(
            "(?i)((?:\\b(?:we ?chat|weixin|whats ?app|skype|telegram|vx|wx)|微信|v信)(?:号|id)?\\s{0,3})(?=[A-Za-z0-9_-]{0,19}[0-9_])([A-Za-z][A-Za-z0-9_-]{4,19})(?![A-Za-z0-9_-])");

    /** 账号前面写了 @ 的不要求带数字。 */
    private static final Pattern AT_HANDLE = Pattern.compile(
            "(?i)(\\b(?:we ?chat|weixin|whats ?app|skype|telegram|tg|line|instagram|insta|ins)\\s{0,3}[:：]?\\s{0,3})(@[A-Za-z0-9_.]{3,32}(?<!\\.))");

    private static final Pattern INTL_PHONE = Pattern.compile("(?<![\\w])\\+\\d[\\d ().-]{6,22}\\d(?![\\w])");

    private static final Pattern US_PHONE = Pattern.compile(
            "(?<![\\w])(?:\\+?1[ .-]?)?(?:\\(\\d{3}\\)[ .-]?\\d{3}[ .-]?\\d{4}|\\d{3}[ .-]\\d{3}[ .-]\\d{4})(?![\\w])");

    /** 3-4-4 分组的手机号（可带 86）、0 开头带分隔的区号座机与手机、带国家码分组的英国手机。 */
    private static final Pattern GROUPED_PHONE = Pattern.compile(
            "(?<![\\w.,-])(?:(?:(?:00)?86[ .-]?)?1[3-9]\\d[ .-]\\d{4}[ .-]\\d{4}"
                    + "|\\(?0\\d{1,4}\\)?[ -]\\d{3,4}[ -]?\\d{3,4}|(?:00)?44[ .-]?7\\d{3}[ .-]?\\d{6}"
                    // 没写加号的国家码加分组：66 9 1234 5678
                    + "|(?:60|61|62|63|64|65|66|81|82|84|852|853|886|91|971)[ -]\\d{1,2}[ -]\\d{3,4}[ -]\\d{4})(?![\\w]|[.,-]\\d)");

    private static final Pattern CN_MOBILE =
            Pattern.compile("(?<![\\w.,-])(?:(?:00)?86)?1[3-9]\\d{9}(?![\\w]|[.,-]\\d)");

    private static final int MAX_PASSES = 4;

    private final Map<String, String> placeholders = new HashMap<>();
    private final Map<String, String> originals = new LinkedHashMap<>();
    private final Map<String, Integer> counters = new HashMap<>();

    public String scrub(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        // 原文里自带的同形文字不是占位符，改掉免得还原时张冠李戴
        String s = PLACEHOLDER.matcher(halfWidth(text)).replaceAll("($1)");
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
        s = replace(s, INTL_EMAIL, 0, "EMAIL", v -> true);
        s = replace(s, SPELLED_EMAIL, 0, "EMAIL", v -> true);
        s = replace(s, BRACKET_AT_EMAIL, 0, "EMAIL", v -> true);
        s = replace(
                s,
                CARD,
                0,
                "CARD",
                v -> containsCard(v) && !CN_MOBILE.matcher(v).matches());
        s = replace(s, LABELLED_PHONE, 2, "PHONE", v -> digits(v) >= 6);
        s = replace(s, INTL_PHONE, 0, "PHONE", v -> digits(v) >= 8 && digits(v) <= 15);
        s = replace(s, US_PHONE, 0, "PHONE", v -> true);
        s = replace(s, GROUPED_PHONE, 0, "PHONE", v -> true);
        s = replace(s, CN_MOBILE, 0, "PHONE", v -> true);
        s = replace(s, AT_HANDLE, 2, "CONTACT", v -> true);
        s = replace(s, HANDLE, 2, "CONTACT", v -> true);
        return replace(s, BARE_HANDLE, 2, "CONTACT", v -> true);
    }

    /** 各种数字、全角字母与邮箱电话用的符号归成半角；中文标点不动（译文与总结还要用原文的标点），不可见字符去掉。 */
    private static String halfWidth(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        text.codePoints().forEach(c -> {
            if (Character.getType(c) == Character.FORMAT) {
                return;
            }
            if (Character.isDigit(c)) {
                sb.append(Character.digit(c, 10));
            } else if ((c >= 'Ａ' && c <= 'Ｚ') || (c >= 'ａ' && c <= 'ｚ') || "＠．＋－＿％".indexOf(c) >= 0) {
                sb.append((char) (c - 0xFEE0));
            } else {
                sb.appendCodePoint(c);
            }
        });
        return sb.toString();
    }

    /** 有没有联系方式、卡号的形状。 */
    public static boolean found(String text) {
        ChatPiiScrubber s = new ChatPiiScrubber();
        s.scrub(text);
        return !s.originals.isEmpty();
    }

    /** 给买家看的回答：占位符一律换成泛称，不还原（买家可以借邮箱、账号夹带任何文字，也就不必再猜哪些字能放行）。 */
    public static String generic(String text, boolean zh) {
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String kind = m.group(1);
            String value;
            if (kind.startsWith("EMAIL_")) {
                value = zh ? "您留的邮箱" : "the email you provided";
            } else if (kind.startsWith("PHONE_")) {
                value = zh ? "您留的电话" : "the phone number you provided";
            } else {
                value = zh ? "您留的联系方式" : "the contact details you provided";
            }
            m.appendReplacement(sb, value);
        }
        return m.appendTail(sb).toString();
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
