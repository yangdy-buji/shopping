package com.yuanyuan.common.pii;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 个人信息掩码（“非功能与安全基线”§5）。日志、事件、链路中不得出现明文邮箱、电话、姓名、地址与卡信息（卡号后四位除外）。
 *
 * <p>两种用法：按已知类别掩码单个值（{@link #mask}）；对自由文本做兜底扫描（{@link #scrub}），识别邮箱、卡号、美国电话号码。
 * 兜底扫描无法识别姓名与地址，这两类必须在源头用 {@link Pii} 标注或按字段名掩码。
 */
public final class PiiMasker {

    public static final String REDACTED = "***";

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");
    /** 13–19 位数字，允许空格或连字符分隔；再用 Luhn 校验减少误杀（如订单号）。 */
    private static final Pattern CARD = Pattern.compile("(?<![\\d-])(?:\\d[ -]?){12,18}\\d(?![\\d-])");
    /** 美国电话：可选 +1，区号可带括号，分隔符为空格、点或连字符。 */
    private static final Pattern US_PHONE =
            Pattern.compile("(?<![\\w])(?:\\+?1[ .-]?)?(?:\\(\\d{3}\\)|\\d{3})[ .-]?\\d{3}[ .-]?\\d{4}(?![\\w])");

    /**
     * 中国大陆手机号的分隔写法与带 86 前缀的连写（138 1234 5678、138-1234-5678、+8613812345678、8613812345678；全局 review 2026-12-19
     * S-08）。连写的 11 位已被 {@link #US_PHONE} 当作“1 + 10 位”掩掉，这里补它盖不到的写法；排在卡号之前，免得带 86 的 13 位被当成卡号候选。
     */
    private static final Pattern CN_MOBILE =
            Pattern.compile("(?<![\\w])(?:\\+?86[ -]?)?1[3-9]\\d[ -]?\\d{4}[ -]?\\d{4}(?![\\w])");

    private PiiMasker() {}

    public static String mask(String value, PiiType type) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        return switch (type) {
            case EMAIL -> maskEmail(value);
            case PHONE -> maskPhone(value);
            case NAME -> maskName(value);
            case CARD -> maskCard(value);
            case IP -> maskIp(value);
            case ADDRESS, GENERIC -> REDACTED;
        };
    }

    /** jane.doe@example.com → j***@example.com。域名保留便于排查投递问题（不足以识别个人）。 */
    public static String maskEmail(String email) {
        int at = email.indexOf('@');
        if (at <= 0) {
            return REDACTED;
        }
        return email.charAt(0) + REDACTED + email.substring(at);
    }

    /** 只保留后两位：(415) 555-0123 → ***23。 */
    public static String maskPhone(String phone) {
        String digits = phone.replaceAll("\\D", "");
        if (digits.length() < 4) {
            return REDACTED;
        }
        return REDACTED + digits.substring(digits.length() - 2);
    }

    /**
     * 中国大陆手机号按快递 / 微信发货信息要求的格式掩码：+86-138****1234（保留前三位与后四位，cn-#36）。不是大陆手机号（11 位、1 开头，
     * 可带 86 / +86 前缀）时返回 null，调用方不发送联系方式。
     */
    public static String maskCnMobile(String phone) {
        if (phone == null) {
            return null;
        }
        String digits = phone.replaceAll("\\D", "");
        if (digits.length() == 13 && digits.startsWith("86")) {
            digits = digits.substring(2);
        }
        if (digits.length() != 11 || digits.charAt(0) != '1') {
            return null;
        }
        return "+86-" + digits.substring(0, 3) + "****" + digits.substring(7);
    }

    /** 每个词只保留首字母：Jane Doe → J*** D***。 */
    public static String maskName(String name) {
        StringBuilder sb = new StringBuilder();
        for (String part : name.trim().split("\\s+")) {
            if (part.isEmpty()) {
                continue;
            }
            if (!sb.isEmpty()) {
                sb.append(' ');
            }
            sb.append(part.charAt(0)).append(REDACTED);
        }
        return sb.isEmpty() ? REDACTED : sb.toString();
    }

    /** 只保留后四位：4242 4242 4242 4242 → ****4242。 */
    public static String maskCard(String card) {
        String digits = card.replaceAll("\\D", "");
        if (digits.length() < 8) {
            return REDACTED;
        }
        return "****" + digits.substring(digits.length() - 4);
    }

    /** IPv4 保留前两段，IPv6 保留前两组。 */
    public static String maskIp(String ip) {
        if (ip.contains(":")) {
            String[] parts = ip.split(":");
            return parts.length >= 2 ? parts[0] + ":" + parts[1] + ":" + REDACTED : REDACTED;
        }
        String[] parts = ip.split("\\.");
        return parts.length == 4 ? parts[0] + "." + parts[1] + ".*.*" : REDACTED;
    }

    /** 对自由文本兜底扫描：邮箱、中国大陆手机号、通过 Luhn 校验的卡号、美国电话号码。 */
    public static String scrub(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = replace(EMAIL, text, PiiMasker::maskEmail);
        result = replace(CN_MOBILE, result, PiiMasker::maskPhone);
        result = replace(CARD, result, PiiMasker::maskCardCandidate);
        result = replace(US_PHONE, result, PiiMasker::maskPhone);
        return result;
    }

    private static String replace(Pattern pattern, String text, java.util.function.UnaryOperator<String> fn) {
        Matcher m = pattern.matcher(text);
        if (!m.find()) {
            return text;
        }
        StringBuilder sb = new StringBuilder();
        do {
            m.appendReplacement(sb, Matcher.quoteReplacement(fn.apply(m.group())));
        } while (m.find());
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 候选数字串可能把卡号后面的数字也吞进来（如 "4000 0025 0000 3155 3ds"），
     * 因此从最长到最短（19 → 13 位）找通过 Luhn 校验的前缀，只掩码该前缀；都不通过则原样保留（多半是订单号等）。
     */
    private static String maskCardCandidate(String candidate) {
        int[] digitEnds = new int[candidate.length()];
        int digits = 0;
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (Character.isDigit(c)) {
                all.append(c);
                digitEnds[digits++] = i + 1;
            }
        }
        for (int len = Math.min(19, digits); len >= 13; len--) {
            if (luhn(all.substring(0, len))) {
                return maskCard(all.substring(0, len)) + candidate.substring(digitEnds[len - 1]);
            }
        }
        return candidate;
    }

    static boolean luhn(String digits) {
        int sum = 0;
        boolean dbl = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (dbl) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            dbl = !dbl;
        }
        return sum % 10 == 0;
    }
}
