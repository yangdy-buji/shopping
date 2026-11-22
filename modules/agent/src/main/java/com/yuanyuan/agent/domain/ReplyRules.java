package com.yuanyuan.agent.domain;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 对外文本（客服回复、评价回复）的代码校验（AI 自动化页「护栏 → 双重校验」「提示注入」；平台 SPI 计划 AI1 步骤 4）：AI 的输出与人批准时的修改都过一遍，
 * 不通过的原因码与动作 {@code validate} 一致。
 *
 * <ul>
 *   <li>{@code reply.blank} / {@code reply.tooLong}：空或超过上限；
 *   <li>{@code pii}：含邮箱、美国电话、卡号、街道地址（{@link PiiGuard} 同一套判定）；
 *   <li>{@code link}：含链接（http、www.）；
 *   <li>{@code promise}：承诺性措辞（「我们会退款 / 补发 / 补偿」「保证」「折扣」「优惠券」「礼品卡」「店铺余额」）——补偿与退款只能由人决定；
 *   <li>{@code incentive}：评价回复里要求改评或删评、给奖励（FTC 16 CFR 465 不得以利益影响评价）；
 *   <li>{@code order.unknown}：提到的订单号不在已查到的订单里（引用的对象必须能查到）。
 * </ul>
 */
public final class ReplyRules {

    public static final int REPLY_MAX = 1200;

    private static final Pattern LINK = Pattern.compile("(?i)(https?://|\\bwww\\.)");
    private static final List<Pattern> PROMISES = List.of(
            Pattern.compile(
                    "(?i)\\b(we|i)\\s*('ll|\\s+will|\\s+can|\\s+are\\s+going\\s+to|\\s+would)\\s+(be\\s+happy\\s+to\\s+)?"
                            + "(refund|reimburse|compensate|credit|replace|reship|send\\s+(you\\s+)?(a\\s+)?(new|replacement|free))"),
            Pattern.compile("(?i)\\bguarantee"),
            Pattern.compile("(?i)\\b(discount|coupon|promo\\s*code|gift\\s*card|store\\s*credit|voucher)s?\\b"),
            Pattern.compile("(?i)\\b\\d{1,3}\\s*%\\s*off\\b"),
            Pattern.compile("(?i)\\bfree\\s+(replacement|item|product|gift|shipping)\\b"));
    private static final List<Pattern> INCENTIVES = List.of(
            Pattern.compile("(?i)\\b(change|update|edit|remove|delete|revise|raise)\\s+(your|the)\\s+(review|rating)"),
            Pattern.compile("(?i)\\b(reward|gift|bonus|cashback)\\b"));
    /** 像订单号、包裹号的记号：至少 8 位的字母数字串，其中有连续 6 位以上数字（与金额、日期、电话、星级区分）。 */
    private static final Pattern ORDER_TOKEN =
            Pattern.compile("(?<![\\w-])(?=[A-Za-z0-9]*\\d{6})[A-Za-z0-9]{8,}(?![\\w-])");

    private ReplyRules() {}

    /**
     * 客服回复的校验。
     *
     * @param knownOrderNos 已查到的订单号（工单关联订单、读工具返回的订单）
     */
    public static List<String> caseReply(String reply, Set<String> knownOrderNos) {
        List<String> errors = common(reply);
        if (!errors.isEmpty() && errors.contains("reply.blank")) {
            return errors;
        }
        for (String token : orderTokens(reply)) {
            if (!contains(knownOrderNos, token)) {
                errors.add("order.unknown");
                break;
            }
        }
        return errors;
    }

    /** 评价回复的校验：另不得提订单号、不得以利益影响评价。 */
    public static List<String> reviewReply(String reply) {
        List<String> errors = common(reply);
        if (errors.contains("reply.blank")) {
            return errors;
        }
        if (!orderTokens(reply).isEmpty()) {
            errors.add("order.unknown");
        }
        for (Pattern p : INCENTIVES) {
            if (p.matcher(reply).find()) {
                errors.add("incentive");
                break;
            }
        }
        return errors;
    }

    /** 内部摘要（工单分类）：只查个人信息与长度。 */
    public static List<String> internalSummary(String summary, int max) {
        List<String> errors = new ArrayList<>();
        String s = summary == null ? "" : summary.strip();
        if (s.isEmpty()) {
            errors.add("summary.blank");
        } else if (s.length() > max) {
            errors.add("summary.tooLong");
        }
        if (PiiGuard.checkOne("summary", s).isPresent()) {
            errors.add("pii");
        }
        return errors;
    }

    /**
     * 拒付证据的文字（商品描述、抗辩说明）：非空、不超长、不含个人信息与链接（证据由人看过后提交给发卡行；买家姓名、地址等由人从订单里补）。
     */
    public static List<String> evidenceText(String text, int max) {
        List<String> errors = new ArrayList<>();
        String s = text == null ? "" : text.strip();
        if (s.isEmpty()) {
            errors.add("text.blank");
            return errors;
        }
        if (s.length() > max) {
            errors.add("text.tooLong");
        }
        if (PiiGuard.checkOne("evidence", s).isPresent()) {
            errors.add("pii");
        }
        if (LINK.matcher(s).find()) {
            errors.add("link");
        }
        return errors;
    }

    /** 文本里像订单号的记号（保持出现顺序）。 */
    public static Set<String> orderTokens(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (text == null) {
            return out;
        }
        Matcher m = ORDER_TOKEN.matcher(text);
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    private static List<String> common(String reply) {
        List<String> errors = new ArrayList<>();
        String s = reply == null ? "" : reply.strip();
        if (s.isEmpty()) {
            errors.add("reply.blank");
            return errors;
        }
        if (s.length() > REPLY_MAX) {
            errors.add("reply.tooLong");
        }
        if (PiiGuard.checkOne("reply", s).isPresent()) {
            errors.add("pii");
        }
        if (LINK.matcher(s).find()) {
            errors.add("link");
        }
        for (Pattern p : PROMISES) {
            if (p.matcher(s).find()) {
                errors.add("promise");
                break;
            }
        }
        return errors;
    }

    private static boolean contains(Set<String> known, String token) {
        if (known == null) {
            return false;
        }
        String t = token.toUpperCase(Locale.ROOT);
        return known.stream()
                .anyMatch(k -> k != null && k.toUpperCase(Locale.ROOT).equals(t));
    }
}
