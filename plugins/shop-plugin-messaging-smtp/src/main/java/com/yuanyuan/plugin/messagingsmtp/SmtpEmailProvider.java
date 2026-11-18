package com.yuanyuan.plugin.messagingsmtp;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.messaging.EmailMessage;
import com.yuanyuan.spi.messaging.EmailPort;
import com.yuanyuan.spi.messaging.MessagingReasons;
import com.yuanyuan.spi.messaging.SendOutcome;
import jakarta.mail.internet.MimeMessage;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 邮件端口（提供方 code {@value #CODE}）：本地与 dev 指向 Mailpit；生产指向 SES 的 SMTP 端点（email-smtp.{region}.amazonaws.com，SMTP 凭证在
 * Secrets Manager，经连接的凭证引用注入）。从平台 channel-messaging 的同名类移入（平台 SPI 计划 M1），组装与分类不变：
 * <ul>
 *   <li>营销邮件用连接参数 {@code marketing-from}（空则同 {@code from}）；附加邮件头去掉换行；有 HTML 时发多部分；
 *   <li>失败按 {@link SmtpFailures} 分类：5xx 与地址、构造错误返回 {@link SendOutcome.Rejected}（终态）；关连接失败（邮件已被接受）算受理；
 *       鉴权失败抛 {@code AUTH_FAILED}，其余抛 {@code RETRYABLE}（可重投）。
 * </ul>
 * 日志与异常消息只有返回码与异常类型：JavaMail 的异常文本会回显收件地址。仍可能重复：服务器已接受邮件但回复丢失（DATA 之后超时）时会重投，SMTP 没有幂等键。
 */
final class SmtpEmailProvider implements EmailPort {

    private static final Logger log = LoggerFactory.getLogger(SmtpEmailProvider.class);

    static final String CODE = "smtp";

    private final Function<CallContext, MailSender> senders;

    /** @param senders 按本次调用的连接参数与凭证造发信器（生产为 {@link #javaMail(CallContext)}，单测换替身） */
    SmtpEmailProvider(Function<CallContext, MailSender> senders) {
        this.senders = senders;
    }

    /** 生产用的发信器：每次发送一个 JavaMail 会话（{@code Session.getInstance}），参数与凭证取自本次调用的连接。 */
    static MailSender javaMail(CallContext ctx) {
        SmtpSettings s = SmtpSettings.of(ctx);
        return new JavaMailSmtpSender(s.javaMailProperties(), s.host(), s.port(), s.username(), s.password(ctx));
    }

    @Override
    public SendOutcome send(CallContext ctx, EmailMessage message) {
        SmtpSettings settings = SmtpSettings.of(ctx);
        MailSender mail = senders.apply(ctx);
        String from = settings.from();
        String marketingFrom = settings.marketingFrom();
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
            return new SendOutcome.Accepted(messageId);
        } catch (MailException | jakarta.mail.MessagingException e) {
            SmtpFailures.Verdict verdict = SmtpFailures.classify(e);
            String type = e.getClass().getSimpleName();
            // 只记分类与返回码：JavaMail 的异常文本会回显收件地址
            switch (verdict.kind()) {
                case DELIVERED -> {
                    log.warn("smtp connection close failed after the message was accepted");
                    return new SendOutcome.Accepted(messageId);
                }
                case PERMANENT -> {
                    String detail = "smtp rejected the message: returnCode=" + verdict.returnCode() + " type=" + type;
                    log.warn("smtp rejected the message: returnCode={} type={}", verdict.returnCode(), type);
                    return new SendOutcome.Rejected(MessagingReasons.REJECTED, detail);
                }
                default -> {
                    String detail = "smtp temporary failure: returnCode=" + verdict.returnCode() + " type=" + type;
                    if (e instanceof MailAuthenticationException) {
                        throw SpiException.authFailed(detail);
                    }
                    throw SpiException.retryable(detail);
                }
            }
        }
    }

    /** 头值去掉换行，防止注入新的邮件头。 */
    static String singleLine(String value) {
        return value.replaceAll("[\\r\\n]+", " ");
    }

    @Override
    public String toString() {
        return "SmtpEmailProvider[" + CODE + "]";
    }
}
