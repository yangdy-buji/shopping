package com.yuanyuan.plugin.messagingsmtp;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.EmailPort;
import com.yuanyuan.spi.messaging.MessagingCapability;
import com.yuanyuan.spi.messaging.MessagingProvider;
import com.yuanyuan.spi.messaging.SmsPort;
import java.util.Optional;
import java.util.Set;

/**
 * SMTP 消息提供方（契约 {@link MessagingProvider}，提供方 code {@code smtp}，包 {@code messaging-smtp}）：只发邮件（纯文本、HTML、附加邮件头）。
 * 用 SMTP 而不是 SES SDK：同一实现覆盖本地（Mailpit）与生产（SES 的 SMTP 端点），退信与投诉经 SNS → web-hook 回传（后续迭代）。
 */
public final class SmtpMessagingProvider implements MessagingProvider {

    private static final Set<String> CAPABILITIES = Set.of(
            MessagingCapability.EMAIL.name(),
            MessagingCapability.EMAIL_HTML.name(),
            MessagingCapability.EMAIL_HEADERS.name());

    private final EmailPort email;

    /** ServiceLoader 用。 */
    public SmtpMessagingProvider() {
        this.email = new SmtpEmailProvider(SmtpEmailProvider::javaMail);
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(
                SmtpEmailProvider.CODE, "SMTP (SES SMTP endpoint / Mailpit)", "1.0", CAPABILITIES);
    }

    /** 只看连接参数与凭证是否齐全（不连接服务器、不发信）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        try {
            SmtpSettings s = SmtpSettings.of(ctx);
            if (s.auth() && s.password(ctx).isBlank()) {
                return HealthStatus.down("smtp password missing", ctx.clock().instant());
            }
            return HealthStatus.up(ctx.clock().instant());
        } catch (SpiException e) {
            return HealthStatus.down(e.getMessage(), ctx.clock().instant());
        }
    }

    @Override
    public Optional<EmailPort> email() {
        return Optional.of(email);
    }

    @Override
    public Optional<SmsPort> sms() {
        return Optional.empty();
    }

    @Override
    public String toString() {
        return "SmtpMessagingProvider[" + SmtpEmailProvider.CODE + "]";
    }
}
