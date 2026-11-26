package com.yuanyuan.channel.messaging.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;

/**
 * B2B 发信连接的启动校验（b2b-#20）。application.yml 的占位符表达不了「配了主机就换连接」，所以由 {@code B2B_MAIL_CONNECTION} 显式选，
 * 这里拒绝半配的组合：连接 {@value #DEDICATED} 只用 {@code B2B_MAIL_*}，漏配时宁可启动失败，也不悄悄改用零售的服务器或凭证。错误消息不含取值。
 *
 * <p>第三个取值 {@value #XS}（b2b-#40）：经 Pandora RPC 调 xs 的邮件服务，不用 {@code B2B_MAIL_*}（配着也不用，不算半配）。Pandora 没开
 * （{@code pandora.enabled} 不是 true）时照常启动、只告警：B2B 邮件记临时失败、按通知的重投等 Pandora 与 xs 恢复。
 */
final class B2bMailConnectionCheck {

    private static final Logger log = LoggerFactory.getLogger(B2bMailConnectionCheck.class);

    static final String DEDICATED = "smtp-b2b";
    static final String SHARED = "smtp-b2b-shared";
    static final String XS = "xs-b2b";

    private B2bMailConnectionCheck() {}

    static void verify(Environment env) {
        String connection = env.getProperty("B2B_MAIL_CONNECTION", SHARED);
        boolean host = has(env, "B2B_MAIL_HOST");
        if (!DEDICATED.equals(connection) && !SHARED.equals(connection) && !XS.equals(connection)) {
            throw new IllegalStateException("B2B_MAIL_CONNECTION must be " + SHARED + ", " + DEDICATED + " or " + XS);
        }
        if (XS.equals(connection)) {
            if (!Boolean.parseBoolean(
                    env.getProperty("pandora.enabled", "false").trim())) {
                log.warn(
                        "B2B_MAIL_CONNECTION={} but Pandora RPC is not enabled (PANDORA_ENABLED / PANDORA_SAR_PATH):"
                                + " B2B mail will fail temporarily and be retried",
                        XS);
            }
            return;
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
