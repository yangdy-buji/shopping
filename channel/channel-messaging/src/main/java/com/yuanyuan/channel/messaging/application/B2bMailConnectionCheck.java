package com.yuanyuan.channel.messaging.application;

import org.springframework.core.env.Environment;

/**
 * B2B 发信连接的启动校验（b2b-#20）。application.yml 的占位符表达不了「配了主机就换连接」，所以由 {@code B2B_MAIL_CONNECTION} 显式选，
 * 这里拒绝半配的组合：连接 {@value #DEDICATED} 只用 {@code B2B_MAIL_*}，漏配时宁可启动失败，也不悄悄改用零售的服务器或凭证。错误消息不含取值。
 */
final class B2bMailConnectionCheck {

    static final String DEDICATED = "smtp-b2b";
    static final String SHARED = "smtp-b2b-shared";

    private B2bMailConnectionCheck() {}

    static void verify(Environment env) {
        String connection = env.getProperty("B2B_MAIL_CONNECTION", SHARED);
        boolean host = has(env, "B2B_MAIL_HOST");
        if (!DEDICATED.equals(connection) && !SHARED.equals(connection)) {
            throw new IllegalStateException("B2B_MAIL_CONNECTION must be " + SHARED + " or " + DEDICATED);
        }
        if (SHARED.equals(connection)) {
            if (host) {
                throw new IllegalStateException(
                        "B2B_MAIL_HOST is set but B2B_MAIL_CONNECTION is not " + DEDICATED + ": set both or neither");
            }
            return;
        }
        if (!host) {
            throw new IllegalStateException("B2B_MAIL_CONNECTION=" + DEDICATED + " requires B2B_MAIL_HOST");
        }
        boolean auth = Boolean.parseBoolean(
                env.getProperty("B2B_MAIL_SMTP_AUTH", "true").trim());
        if (auth && !(has(env, "B2B_MAIL_USERNAME") && has(env, "B2B_MAIL_PASSWORD"))) {
            throw new IllegalStateException(
                    "B2B_MAIL_CONNECTION=" + DEDICATED + " requires B2B_MAIL_USERNAME and B2B_MAIL_PASSWORD");
        }
    }

    private static boolean has(Environment env, String key) {
        String v = env.getProperty(key);
        return v != null && !v.isBlank();
    }
}
