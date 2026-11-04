package com.yuanyuan.search.domain;

import com.yuanyuan.common.pii.PiiMasker;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 查询词的归一化与“不能落库”判定（纯函数）。干预规则、联想词与查询统计都按归一化后的词比较。
 *
 * <p>买家会把邮箱、电话、卡号、地址贴进搜索框：这类查询不进统计、不进热搜、不写日志（设计“查询日志”不关联 buyer_id 只解决了一半）。
 * 宁可错杀：查询统计只用于运营报表，少记一个长数字串没有业务损失。
 */
public final class SearchTerms {

    public static final int MAX_LENGTH = 128;

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    /** 门牌 + 街道（"123 main st"、"500 w oak avenue apt 4"）：搜索词里基本不会合法出现。 */
    private static final Pattern STREET_ADDRESS = Pattern.compile(
            "\\b\\d{1,6}\\s+(?:[\\p{L}.'-]+\\s+){1,4}(?:st|street|ave|avenue|rd|road|blvd|boulevard|dr|drive|ln|lane|ct|court"
                    + "|way|pl|place|pkwy|parkway|hwy|highway|ter|terrace|cir|circle)\\b\\.?");
    /** SSN：3-2-4。 */
    private static final Pattern SSN = Pattern.compile("\\b\\d{3}-\\d{2}-\\d{4}\\b");
    /** 平台的订单号、售后单号等业务单号（字母前缀 + 长数字）会关联到个人，不进统计。 */
    private static final Pattern BIZ_NO = Pattern.compile("\\b[a-z]{1,4}-?\\d{10,}\\b");
    /** 只由数字组成的 10–11 位串多半是电话（PiiMasker 只识别带分隔或恰好 10 位的格式）。 */
    private static final Pattern LONG_DIGITS = Pattern.compile("\\b\\d{10,11}\\b");

    private SearchTerms() {}

    /** strip、转小写（Locale.ROOT）、合并空白、截到 128 字符；空白返回空串。 */
    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String s = WHITESPACE.matcher(raw.strip()).replaceAll(" ").toLowerCase(Locale.ROOT);
        return s.length() > MAX_LENGTH ? s.substring(0, MAX_LENGTH).stripTrailing() : s;
    }

    /** 疑似个人信息（邮箱、电话、卡号、SSN、街道地址、业务单号）：不进统计与热搜。入参须已归一化。 */
    public static boolean looksSensitive(String normalized) {
        if (normalized == null || normalized.isEmpty()) {
            return false;
        }
        return !PiiMasker.scrub(normalized).equals(normalized)
                || SSN.matcher(normalized).find()
                || LONG_DIGITS.matcher(normalized).find()
                || BIZ_NO.matcher(normalized).find()
                || STREET_ADDRESS.matcher(normalized).find();
    }

    /** 站内路径：以单个 / 开头，不含反斜杠与控制字符（防开放重定向）。 */
    public static boolean isSitePath(String url) {
        if (url == null || url.length() > 512 || !url.startsWith("/") || url.startsWith("//")) {
            return false;
        }
        return url.chars().noneMatch(c -> c == '\\' || c <= 0x20 || c == 0x7f);
    }
}
