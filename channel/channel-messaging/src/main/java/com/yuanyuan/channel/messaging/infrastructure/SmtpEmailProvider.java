package com.yuanyuan.channel.messaging.infrastructure;

import com.yuanyuan.channel.messaging.api.ChannelProvider;
import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import jakarta.mail.internet.MimeMessage;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * 失败按 {@link SmtpFailures} 分类：5xx 与地址错误抛 CHANNEL_EMAIL_REJECTED（终态）；其余抛 {@link ChannelTemporaryException}（可重投）。
 * 仍可能重复：服务器已接受邮件但回复丢失（DATA 之后超时）时会重投，SMTP 没有幂等键。
 */
@Component
class SmtpEmailProvider implements ChannelProvider {

    private static final Logger log = LoggerFactory.getLogger(SmtpEmailProvider.class);

    static final String CODE = "smtp";
    private static final Capabilities CAPABILITIES = new Capabilities(true, true);

    private final JavaMailSender mail;
    private final String from;
    private final String marketingFrom;

    SmtpEmailProvider(
            JavaMailSender mail,
            @Value("${shop.messaging.email.from:Yuanyuan <no-reply@yuanyuan.local>}") String from,
            @Value("${shop.messaging.email.marketing-from:}") String marketingFrom) {
        this.mail = mail;
        this.from = from;
        this.marketingFrom = marketingFrom;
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
        String messageId = "<" + UUID.randomUUID() + "@yuanyuan>";
        try {
            MimeMessage mime = mail.createMimeMessage();
            boolean html = message.htmlBody() != null;
            MimeMessageHelper h = new MimeMessageHelper(mime, html, "UTF-8");
            // 通知与统计 §3：营销邮件走单独的发件人（子域）；未配置时与事务类相同
            h.setFrom(message.promotional() && !marketingFrom.isBlank() ? marketingFrom : from);
            h.setTo(message.to());
            h.setSubject(message.subject() == null ? "" : message.subject());
            if (html) {
                h.setText(message.textBody(), message.htmlBody());
            } else {
                h.setText(message.textBody(), false);
            }
            mime.setHeader("Message-ID", messageId);
            for (Map.Entry<String, String> header : message.headers().entrySet()) {
                mime.setHeader(header.getKey(), singleLine(header.getValue()));
            }
            mail.send(mime);
            return new SendReceipt(MessageChannel.EMAIL, CODE, messageId);
        } catch (MailException | jakarta.mail.MessagingException e) {
            SmtpFailures.Verdict verdict = SmtpFailures.classify(e);
            // 只记分类与返回码：JavaMail 的异常文本会回显收件地址
            switch (verdict.kind()) {
                case DELIVERED -> {
                    log.warn("smtp connection close failed after the message was accepted");
                    return new SendReceipt(MessageChannel.EMAIL, CODE, messageId);
                }
                case PERMANENT -> {
                    log.warn(
                            "smtp rejected the message: returnCode={} type={}",
                            verdict.returnCode(),
                            e.getClass().getSimpleName());
                    throw new BizException(
                            MessagingError.CHANNEL_EMAIL_REJECTED,
                            MessagingError.CHANNEL_EMAIL_REJECTED.defaultMessage());
                }
                default ->
                    throw new ChannelTemporaryException(
                            MessagingError.CHANNEL_EMAIL_UNAVAILABLE,
                            "smtp temporary failure: returnCode=" + verdict.returnCode() + " type="
                                    + e.getClass().getSimpleName());
            }
        }
    }

    /** 头值去掉换行，防止注入新的邮件头。 */
    static String singleLine(String value) {
        return value.replaceAll("[\\r\\n]+", " ");
    }
}
