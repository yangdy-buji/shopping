package com.yuanyuan.channel.messaging.infrastructure;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import jakarta.mail.internet.MimeMessage;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/**
 * 邮件渠道供应商 smtp（{@link ChannelProvider}）：本地与 dev 指向 Mailpit；生产指向 SES 的 SMTP 端点
 * （email-smtp.{region}.amazonaws.com，SMTP 凭证在 Secrets Manager）。
 * 用 SMTP 而不是 SES SDK：同一实现覆盖本地与生产，少一个依赖；退信与投诉经 SNS → web-hook 回传（后续迭代）。
 * 路由：shop.messaging.routes.email=smtp（默认）。
 */
@Component
class SmtpEmailProvider implements ChannelProvider {

    static final String CODE = "smtp";
    private static final Capabilities CAPABILITIES = new Capabilities(true, true);

    private final JavaMailSender mail;
    private final String from;

    SmtpEmailProvider(
            JavaMailSender mail,
            @Value("${shop.messaging.email.from:Yuanyuan <no-reply@yuanyuan.local>}") String from) {
        this.mail = mail;
        this.from = from;
    }

    @Override
    public MessageChannel channel() {
        return MessageChannel.EMAIL;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public Capabilities capabilities() {
        return CAPABILITIES;
    }

    @Override
    public SendReceipt send(OutboundMessage message) {
        try {
            MimeMessage mime = mail.createMimeMessage();
            boolean html = message.htmlBody() != null;
            MimeMessageHelper h = new MimeMessageHelper(mime, html, "UTF-8");
            h.setFrom(from);
            h.setTo(message.to());
            h.setSubject(message.subject() == null ? "" : message.subject());
            if (html) {
                h.setText(message.textBody(), message.htmlBody());
            } else {
                h.setText(message.textBody(), false);
            }
            String messageId = "<" + UUID.randomUUID() + "@yuanyuan>";
            mime.setHeader("Message-ID", messageId);
            mail.send(mime);
            return new SendReceipt(MessageChannel.EMAIL, CODE, messageId);
        } catch (MailException | jakarta.mail.MessagingException e) {
            throw new BizException(
                    MessagingError.CHANNEL_EMAIL_UNAVAILABLE,
                    MessagingError.CHANNEL_EMAIL_UNAVAILABLE.defaultMessage(),
                    e);
        }
    }
}
