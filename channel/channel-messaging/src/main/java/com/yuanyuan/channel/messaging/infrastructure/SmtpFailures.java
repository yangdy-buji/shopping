package com.yuanyuan.channel.messaging.infrastructure;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPSenderFailedException;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.MailParseException;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.MailSendException;

/**
 * SMTP 失败分类（变更 iteration-5 #302，取代 #291）。按服务器返回码判断，不按异常类型：
 * <ul>
 *   <li>5xx、地址格式错、邮件构造错：终态，重试也不会成功；
 *   <li>4xx（SES 限流 454、421 服务暂不可用）、连接失败、超时：临时故障，稍后重投；
 *   <li>鉴权失败（虽是 535）：临时。这是凭证配置问题，记终态的话一次密钥轮换会把这段时间的邮件全部判死；修好后应继续投递。
 * </ul>
 */
final class SmtpFailures {

    /** 邮件已被服务器接受、只是关连接失败：不能算失败，否则重投就是重复发信。 */
    private static final String CLOSE_AFTER_SEND = "Failed to close server connection after message sending";

    enum Kind {
        DELIVERED,
        PERMANENT,
        TEMPORARY
    }

    /**
     * @param returnCode SMTP 返回码，没有时为 0
     */
    record Verdict(Kind kind, int returnCode) {}

    private SmtpFailures() {}

    static Verdict classify(Exception e) {
        if (e instanceof MailSendException send
                && send.getFailedMessages().isEmpty()
                && send.getMessage() != null
                && send.getMessage().startsWith(CLOSE_AFTER_SEND)) {
            return new Verdict(Kind.DELIVERED, 0);
        }
        if (e instanceof MailAuthenticationException) {
            return new Verdict(Kind.TEMPORARY, 0);
        }
        if (e instanceof MailParseException || e instanceof MailPreparationException) {
            return new Verdict(Kind.PERMANENT, 0);
        }
        // setTo 等构造期的 MessagingException：不是服务器的回答，重试结果一样
        if (e instanceof MessagingException && !(e instanceof MailException)) {
            return new Verdict(Kind.PERMANENT, 0);
        }
        int code = worstReturnCode(e);
        if (code >= 500) {
            return new Verdict(Kind.PERMANENT, code);
        }
        return new Verdict(Kind.TEMPORARY, code);
    }

    /** 遍历 Spring 的异常表、cause 与 JavaMail 的 nextException；多个返回码取最大（有 5xx 就是终态）。 */
    private static int worstReturnCode(Throwable root) {
        int worst = 0;
        if (root instanceof MailSendException send) {
            for (Exception nested : send.getMessageExceptions()) {
                worst = Math.max(worst, walk(nested));
            }
        }
        return Math.max(worst, walk(root));
    }

    private static int walk(Throwable t) {
        int worst = 0;
        int guard = 0;
        Throwable current = t;
        while (current != null && guard++ < 16) {
            worst = Math.max(worst, returnCode(current));
            if (current instanceof AddressException) {
                worst = Math.max(worst, 553);
            }
            Throwable next = current instanceof MessagingException m ? m.getNextException() : null;
            current = next != null ? next : current.getCause();
        }
        return worst;
    }

    private static int returnCode(Throwable t) {
        if (t instanceof SMTPAddressFailedException a) {
            return a.getReturnCode();
        }
        if (t instanceof SMTPSendFailedException s) {
            return s.getReturnCode();
        }
        if (t instanceof SMTPSenderFailedException s) {
            return s.getReturnCode();
        }
        return 0;
    }
}
