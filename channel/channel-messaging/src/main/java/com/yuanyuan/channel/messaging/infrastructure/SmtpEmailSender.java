package com.yuanyuan.channel.messaging.infrastructure;

import com.yuanyuan.channel.messaging.api.EmailSender;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.common.BizException;
import jakarta.mail.internet.MimeMessage;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/**
 * SMTP 发信：本地与 dev 指向 Mailpit；生产指向 SES 的 SMTP 端点（email-smtp.{region}.amazonaws.com，SMTP 凭证在 Secrets Manager）。
 * 用 SMTP 而不是 SES SDK：同一实现覆盖本地与生产，少一个依赖；退信与投诉经 SNS → web-hook 回传（后续迭代）。
 */
@Component
class SmtpEmailSender implements EmailSender {

    private final JavaMailSender mail;
    private final String from;
    private final String provider;

    SmtpEmailSender(
            JavaMailSender mail,
            @Value("${shop.messaging.email.from:Yuanyuan <no-reply@yuanyuan.local>}") String from,
            @Value("${shop.messaging.email.provider:smtp}") String provider) {
        this.mail = mail;
        this.from = from;
        this.provider = provider;
    }

    @Override
    public EmailResult send(EmailMessage message) {
        try {
            MimeMessage mime = mail.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(mime, false, "UTF-8");
            h.setFrom(from);
            h.setTo(message.to());
            h.setSubject(message.subject());
            h.setText(message.textBody(), false);
            String messageId = "<" + UUID.randomUUID() + "@yuanyuan>";
            mime.setHeader("Message-ID", messageId);
            mail.send(mime);
            return new EmailResult(provider, messageId);
        } catch (MailException | jakarta.mail.MessagingException e) {
            throw new BizException(
                    MessagingError.CHANNEL_EMAIL_UNAVAILABLE,
                    MessagingError.CHANNEL_EMAIL_UNAVAILABLE.defaultMessage(),
                    e);
        }
    }
}
