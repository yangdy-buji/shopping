package com.yuanyuan.plugin.messagingsmtp;

import jakarta.mail.internet.MimeMessage;

/** 发信器（对应 Spring {@code JavaMailSender} 用到的两个方法）：单测替换成替身，生产为 {@link JavaMailSmtpSender}。 */
interface MailSender {

    MimeMessage createMimeMessage();

    /** @throws MailException 连接、鉴权、发送或关闭连接失败 */
    void send(MimeMessage message);
}
