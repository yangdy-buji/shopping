package com.yuanyuan.user.domain;

import com.yuanyuan.user.api.ConsentStatus;
import com.yuanyuan.user.api.PrivacyRequestType;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** 同意与隐私请求的纯规则（隐私与合规（美国）“同意与偏好管理”“权利请求编排”）。 */
public final class PrivacyRules {

    /** 权利请求默认答复期限：收到后 45 天（以加州为基准）。 */
    public static final Duration RESPONSE_PERIOD = Duration.ofDays(45);

    private static final Pattern VISITOR_ID = Pattern.compile("^[A-Za-z0-9-]{8,64}$");
    private static final Pattern TEXT_VERSION = Pattern.compile("^[A-Za-z0-9._-]{1,32}$");
    private static final Set<String> STATES = Set.of(
            "AL", "AK", "AZ", "AR", "CA", "CO", "CT", "DE", "DC", "FL", "GA", "HI", "ID", "IL", "IN", "IA", "KS", "KY",
            "LA", "ME", "MD", "MA", "MI", "MN", "MS", "MO", "MT", "NE", "NV", "NH", "NJ", "NM", "NY", "NC", "ND", "OH",
            "OK", "OR", "PA", "RI", "SC", "SD", "TN", "TX", "UT", "VT", "VA", "WA", "WV", "WI", "WY", "PR");
    private static final DateTimeFormatter DUE_DATE =
            DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US).withZone(ZoneId.of("America/Los_Angeles"));

    private PrivacyRules() {}

    /** 合并访客与账号的同一用途：拒绝或撤回优先（取更严格的一方）；一方为空取另一方。 */
    public static ConsentStatus stricter(ConsentStatus a, ConsentStatus b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        if (a != ConsentStatus.GRANTED) {
            return a;
        }
        return b;
    }

    public static boolean validVisitorId(String id) {
        return id != null && VISITOR_ID.matcher(id).matches();
    }

    public static boolean validTextVersion(String v) {
        return v != null && TEXT_VERSION.matcher(v).matches();
    }

    /** 买家自选的居住州：合法两位州码（大写）或空。 */
    public static String jurisdiction(String state) {
        if (state == null || state.isBlank()) {
            return null;
        }
        String s = state.trim().toUpperCase(Locale.ROOT);
        return STATES.contains(s) ? s : null;
    }

    /** 游客（未登录）只能提交无需验证身份的退出出售 / 共享。 */
    public static boolean requiresSignIn(PrivacyRequestType type) {
        return type != PrivacyRequestType.OPT_OUT_SALE;
    }

    public static Instant dueAt(Instant receivedAt) {
        return receivedAt.plus(RESPONSE_PERIOD);
    }

    /** 回执邮件中的期限（洛杉矶业务日）。 */
    public static String formatDueDate(Instant dueAt) {
        return DUE_DATE.format(dueAt);
    }

    /** 回执邮件中的请求描述：“We received your request to {phrase} your personal information.” */
    public static String phrase(PrivacyRequestType type) {
        return switch (type) {
            case ACCESS -> "know about (access)";
            case DELETE -> "delete";
            case CORRECT -> "correct";
            case EXPORT -> "get a copy of";
            case OPT_OUT_SALE -> "opt out of the sale or sharing of";
        };
    }

    public static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
