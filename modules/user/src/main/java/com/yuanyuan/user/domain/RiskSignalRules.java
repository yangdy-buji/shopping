package com.yuanyuan.user.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;

/**
 * 上线加固风控信号的纯规则（用户“风控”信号表；一期收尾 A7，设计变更 iteration-4 #320–#323）：一次性邮箱域名、账号注册时长、
 * 近 24 小时未付关单与付款失败次数。阈值由调用方从 sys_config 读出后传入。
 */
public final class RiskSignalRules {

    public static final String DISPOSABLE_EMAIL = "DISPOSABLE_EMAIL";
    public static final String NEW_ACCOUNT = "NEW_ACCOUNT";
    public static final String UNPAID_CLOSES = "UNPAID_CLOSES";
    public static final String PAY_FAILURES = "PAY_FAILURES";

    /** 新账号信号的分值（只加分与原因码；与库存紧张同时出现才升为 CHALLENGE）。 */
    public static final int NEW_ACCOUNT_SCORE = 20;

    private RiskSignalRules() {}

    /** 邮箱的域名（小写），无效返回 null。 */
    public static String domainOf(String email) {
        if (email == null) {
            return null;
        }
        int at = email.lastIndexOf('@');
        if (at < 0 || at == email.length() - 1) {
            return null;
        }
        return email.substring(at + 1).trim().toLowerCase(Locale.ROOT);
    }

    /** 域名或其任一上级域名在名单中即命中（a.b.mailinator.com 命中 mailinator.com）。 */
    public static boolean disposable(String email, Set<String> domains) {
        String d = domainOf(email);
        while (d != null && !d.isEmpty()) {
            if (domains.contains(d)) {
                return true;
            }
            int dot = d.indexOf('.');
            if (dot < 0) {
                return false;
            }
            d = d.substring(dot + 1);
            if (d.indexOf('.') < 0) {
                // 只剩顶级域（com）时不再比较
                return false;
            }
        }
        return false;
    }

    /** 注册时长低于阈值。createdAt 为空按非新账号。 */
    public static boolean newAccount(Instant createdAt, Instant now, Duration threshold) {
        return createdAt != null && createdAt.isAfter(now.minus(threshold));
    }

    /** 计数达到阈值（阈值 ≤ 0 视为关闭）。 */
    public static boolean reached(long count, int threshold) {
        return threshold > 0 && count >= threshold;
    }
}
