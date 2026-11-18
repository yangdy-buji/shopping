package com.yuanyuan.plugin.messagingsmtp;

/**
 * 邮件发送异常的基类。移植自 Spring Framework {@code org.springframework.mail.MailException}（Apache-2.0）：包不能用平台的 Spring 邮件类
 * （{@code org.springframework} 在共享白名单里，平台已不带 spring-context-support 的邮件部分与 JavaMail），分类规则 {@link SmtpFailures} 按这套类型判断，
 * 与迁移前逐项一致。
 */
abstract class MailException extends RuntimeException {

    MailException(String msg) {
        super(msg);
    }

    MailException(String msg, Throwable cause) {
        super(msg, cause);
    }
}
