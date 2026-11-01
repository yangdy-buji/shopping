package com.yuanyuan.channel.messaging.api;

/**
 * 邮件发送（渠道模块：SES，本地 Mailpit；非功能与安全基线 §4：超时 5 秒，由调用方异步重试）。
 * 只被 notification、report 调用；正文含个人信息，渠道模块不记录收件地址与正文。
 */
public interface EmailSender {

    EmailResult send(EmailMessage message);

    record EmailMessage(String to, String subject, String textBody) {}

    /** @param providerMessageId 渠道返回的消息 id，回执与退信关联用 */
    record EmailResult(String provider, String providerMessageId) {}
}
