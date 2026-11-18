package com.yuanyuan.plugin.messagingsmtp;

import jakarta.mail.Address;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.MimeMessage;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * 一次发送的 SMTP 客户端：移植自 Spring {@code JavaMailSenderImpl#doSend}（Apache-2.0），线格式与迁移前逐项一致（{@code SmtpWireParityTest}）：
 *
 * <ul>
 *   <li>{@code Session.getInstance(属性)}（不用全局缺省会话），协议 smtp；用户名、口令为空串时按 null 连接（不鉴权）；
 *   <li>没有发送时间时补上；先取出 Message-ID，{@code saveChanges()} 之后写回（否则 JavaMail 会换成自己生成的，发送日志里的 id 对不上）；
 *   <li>连接鉴权失败 → {@link MailAuthenticationException}；连接其他失败 → {@link MailSendException}「Mail server connection failed」；
 *       发送失败记进失败表；关连接失败：有失败邮件时为「…after message failures」，否则为「…after message sending」（邮件已被接受）。
 * </ul>
 */
final class JavaMailSmtpSender implements MailSender {

    private final Session session;
    private final String host;
    private final int port;
    private final String username;
    private final String password;

    JavaMailSmtpSender(Properties properties, String host, int port, String username, String password) {
        this.session = Session.getInstance(properties);
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
    }

    @Override
    public MimeMessage createMimeMessage() {
        return new MimeMessage(session);
    }

    @Override
    public void send(MimeMessage message) {
        Map<Object, Exception> failedMessages = new LinkedHashMap<>();
        Transport transport;
        try {
            transport = connectTransport();
        } catch (AuthenticationFailedException ex) {
            throw new MailAuthenticationException(ex);
        } catch (Exception ex) {
            failedMessages.put(message, ex);
            throw new MailSendException("Mail server connection failed", ex, failedMessages);
        }
        try {
            try {
                if (message.getSentDate() == null) {
                    message.setSentDate(new Date());
                }
                String messageId = message.getMessageID();
                message.saveChanges();
                if (messageId != null) {
                    // 保留调用方设的 Message-ID（saveChanges 会换掉）
                    message.setHeader("Message-ID", messageId);
                }
                Address[] addresses = message.getAllRecipients();
                transport.sendMessage(message, addresses != null ? addresses : new Address[0]);
            } catch (Exception ex) {
                failedMessages.put(message, ex);
            }
        } finally {
            try {
                transport.close();
            } catch (Exception ex) {
                if (!failedMessages.isEmpty()) {
                    throw new MailSendException(
                            "Failed to close server connection after message failures", ex, failedMessages);
                } else {
                    throw new MailSendException("Failed to close server connection after message sending", ex);
                }
            }
        }
        if (!failedMessages.isEmpty()) {
            throw new MailSendException(failedMessages);
        }
    }

    private Transport connectTransport() throws jakarta.mail.MessagingException {
        String user = username;
        String pass = password;
        if ("".equals(user)) {
            user = null;
            if ("".equals(pass)) {
                pass = null;
            }
        }
        Transport transport = session.getTransport("smtp");
        transport.connect(host, port, user, pass);
        return transport;
    }
}
