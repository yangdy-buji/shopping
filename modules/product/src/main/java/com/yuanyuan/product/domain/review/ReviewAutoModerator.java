package com.yuanyuan.product.domain.review;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 评价自动审核（设计“审核与展示”第 1 条）：过滤个人信息（电话、邮箱、街道地址）、链接广告、脏话敏感词、与商品无关的内容。
 * 结果只有 PASS（直接发布）与 SUSPECT（进入人工队列）：自动审核不直接驳回，驳回只由人工按公开的规则作出（变更 iteration-5 #39）。
 * <p><b>入参不含星级</b>：审核标准与星级无关（FTC 16 CFR 465 不得压制差评），由签名从结构上保证。
 */
public final class ReviewAutoModerator {

    public static final String RULE_VERSION = "2026-11-03";

    public static final String PII = "PII";
    public static final String LINK_AD = "LINK_AD";
    public static final String PROFANITY = "PROFANITY";
    public static final String OFF_TOPIC = "OFF_TOPIC";

    public enum Result {
        PASS,
        SUSPECT
    }

    public record Outcome(Result result, List<String> ruleCodes) {}

    private static final Pattern EMAIL =
            Pattern.compile("[A-Za-z0-9._%+-]+\\s*(@|\\(at\\)|\\[at\\])\\s*[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    /** 美国电话（含 +1、括号、点与横线分隔）与 10 位以上连续数字。 */
    private static final Pattern PHONE =
            Pattern.compile("(\\+?1[\\s.-]?)?\\(?\\d{3}\\)?[\\s.-]?\\d{3}[\\s.-]?\\d{4}\\b|\\d{10,}");

    private static final Pattern STREET = Pattern.compile(
            "\\b\\d{1,6}\\s+(?:[A-Za-z0-9.]+\\s+){1,4}(street|st|avenue|ave|road|rd|boulevard|blvd|lane|ln|drive|dr|court|ct|way|place|pl|terrace|parkway|pkwy)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LINK = Pattern.compile(
            "(https?://|www\\.)\\S+|\\b[a-z0-9-]+\\.(com|net|org|io|shop|store|co|us|biz|info|xyz)\\b(/\\S*)?",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern AD = Pattern.compile(
            "\\b(promo code|coupon code|discount code|use code|dm me|whatsapp|telegram|cash ?app|venmo|buy (it )?(cheaper|here) at)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern LETTER = Pattern.compile("\\p{L}");
    private static final Pattern REPEAT = Pattern.compile("(.)\\1{9,}");

    /** 内置词表（小写，整词匹配）；运营可经 sys_config review.blocked-words 追加。 */
    static final Set<String> BUILT_IN_WORDS =
            Set.of("fuck", "fucking", "shit", "bitch", "cunt", "asshole", "motherfucker", "bastard");

    private ReviewAutoModerator() {}

    /**
     * @param content 评价正文（已 trim）
     * @param extraWords 运营追加的敏感词（小写）
     */
    public static Outcome moderate(String content, Collection<String> extraWords) {
        String text = content == null ? "" : content;
        List<String> codes = new ArrayList<>();
        if (EMAIL.matcher(text).find()
                || PHONE.matcher(text).find()
                || STREET.matcher(text).find()) {
            codes.add(PII);
        }
        if (LINK.matcher(text).find() || AD.matcher(text).find()) {
            codes.add(LINK_AD);
        }
        if (containsWord(text, BUILT_IN_WORDS) || (extraWords != null && containsWord(text, extraWords))) {
            codes.add(PROFANITY);
        }
        if (!LETTER.matcher(text).find() || REPEAT.matcher(text).find()) {
            codes.add(OFF_TOPIC);
        }
        return new Outcome(codes.isEmpty() ? Result.PASS : Result.SUSPECT, List.copyOf(codes));
    }

    static boolean containsWord(String text, Collection<String> words) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String w : words) {
            if (w == null || w.isBlank()) {
                continue;
            }
            String word = w.trim().toLowerCase(Locale.ROOT);
            if (Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(word) + "(?![\\p{L}\\p{N}])")
                    .matcher(lower)
                    .find()) {
                return true;
            }
        }
        return false;
    }
}
