package com.yuanyuan.plugin.messagingsmtp;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import java.util.Properties;

/**
 * 连接参数（{@code CallContext.settings()}，平台按连接 {@code smtp-main} 注入；取值与迁移前的 {@code spring.mail.*}、{@code shop.messaging.email.*} 同源）：
 *
 * <ul>
 *   <li>{@code host}（必填）、{@code port}（缺省 25）、{@code username}（可空）；
 *   <li>{@code auth}（缺省 false）：为 true 时口令取凭证 {@code password}（缺失即 AUTH_FAILED），否则不取；
 *   <li>{@code starttls}（缺省 false）；{@code connect-timeout-ms}（缺省 3000）、{@code read-timeout-ms}（缺省 5000）、{@code write-timeout-ms}（缺省 5000）；
 *   <li>{@code from}（缺省 {@value #DEFAULT_FROM}）、{@code marketing-from}（营销邮件发件人，空则同 from）。
 * </ul>
 */
record SmtpSettings(
        String host,
        int port,
        String username,
        boolean auth,
        boolean starttls,
        int connectTimeoutMs,
        int readTimeoutMs,
        int writeTimeoutMs,
        String from,
        String marketingFrom) {

    static final String DEFAULT_FROM = "VS Mall <no-reply@yuanyuan.local>";

    static SmtpSettings of(CallContext ctx) {
        String host = text(ctx, "host", "");
        if (host.isBlank()) {
            throw SpiException.invalidRequest("smtp setting missing: host");
        }
        String from = text(ctx, "from", "");
        return new SmtpSettings(
                host.trim(),
                number(ctx, "port", 25),
                text(ctx, "username", ""),
                Boolean.parseBoolean(text(ctx, "auth", "false").trim()),
                Boolean.parseBoolean(text(ctx, "starttls", "false").trim()),
                number(ctx, "connect-timeout-ms", 3000),
                number(ctx, "read-timeout-ms", 5000),
                number(ctx, "write-timeout-ms", 5000),
                from.isBlank() ? DEFAULT_FROM : from,
                text(ctx, "marketing-from", ""));
    }

    /** 与迁移前 {@code spring.mail.properties.*} 相同的 JavaMail 属性。 */
    Properties javaMailProperties() {
        Properties p = new Properties();
        p.setProperty("mail.smtp.connectiontimeout", String.valueOf(connectTimeoutMs));
        p.setProperty("mail.smtp.timeout", String.valueOf(readTimeoutMs));
        p.setProperty("mail.smtp.writetimeout", String.valueOf(writeTimeoutMs));
        p.setProperty("mail.smtp.auth", String.valueOf(auth));
        p.setProperty("mail.smtp.starttls.enable", String.valueOf(starttls));
        return p;
    }

    /** 本连接的口令：鉴权时必填（凭证 {@code password}），否则为空串（按不鉴权连接）。 */
    String password(CallContext ctx) {
        return auth ? ctx.credentials().require("password") : "";
    }

    private static String text(CallContext ctx, String key, String fallback) {
        return ctx.setting(key).orElse(fallback);
    }

    private static int number(CallContext ctx, String key, int fallback) {
        String v = ctx.setting(key).map(String::trim).orElse("");
        if (v.isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw SpiException.invalidRequest("smtp setting is not a number: " + key);
        }
    }
}
