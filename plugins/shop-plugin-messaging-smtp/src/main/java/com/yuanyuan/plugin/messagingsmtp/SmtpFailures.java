package com.yuanyuan.plugin.messagingsmtp;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.AddressException;
import java.util.regex.Pattern;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.eclipse.angus.mail.smtp.SMTPSendFailedException;
import org.eclipse.angus.mail.smtp.SMTPSenderFailedException;

/**
 * SMTP 失败分类（变更 iteration-5 #302，取代 #291；平台 SPI 计划 M1 从平台 channel-messaging 原样移入，platform-spi #863）。按服务器返回码判断，
 * 不按异常类型：
 * <ul>
 *   <li>5xx、地址格式错、邮件构造错：终态，重试也不会成功；
 *   <li>4xx（SES 限流 454、421 服务暂不可用）、连接失败、超时：临时故障，稍后重投；
 *   <li>鉴权失败（虽是 535）：临时。这是凭证配置问题，记终态的话一次密钥轮换会把这段时间的邮件全部判死；修好后应继续投递。
 *   <li>发信额度用满（虽是 5xx，如 SES 的 {@code 554 Message rejected: Daily message quota exceeded}、Resend 免费版每天 100 封）：临时。
 *       额度是账号的问题、与这封邮件无关，第二天或升级套餐后可以发出；记终态会把这段时间的验证码与订单邮件全部判死。按服务器回答的文字识别（quota、
 *       sending limit、rate exceeded、too many），返回码不可靠。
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
        if (quotaExceeded(e)) {
            return new Verdict(Kind.TEMPORARY, code);
        }
        if (code >= 500) {
            return new Verdict(Kind.PERMANENT, code);
        }
        return new Verdict(Kind.TEMPORARY, code);
    }

    private static final Pattern QUOTA = Pattern.compile(
            "quota|sending limit|send limit|rate exceeded|rate limit|too many|daily limit", Pattern.CASE_INSENSITIVE);

    /** 服务器的回答（异常链与失败表里的消息）是否说额度或速率用满。 */
    static boolean quotaExceeded(Throwable root) {
        if (root instanceof MailSendException send) {
            for (Exception nested : send.getMessageExceptions()) {
                if (mentionsQuota(nested)) {
                    return true;
                }
            }
        }
        return mentionsQuota(root);
    }

    private static boolean mentionsQuota(Throwable t) {
        int guard = 0;
        Throwable current = t;
        while (current != null && guard++ < 16) {
            String m = current.getMessage();
            if (m != null && QUOTA.matcher(m).find()) {
                return true;
            }
            Throwable next = current instanceof MessagingException me ? me.getNextException() : null;
            current = next != null ? next : current.getCause();
        }
        return false;
    }

    /** 遍历发送异常的失败表、cause 与 JavaMail 的 nextException；多个返回码取最大（有 5xx 就是终态）。 */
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
