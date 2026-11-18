package com.yuanyuan.plugin.messagingsmtp;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 发送失败（移植自 Spring {@code MailSendException}）：带每封失败邮件的异常。与 Spring 不同，{@link #getMessage()} 只返回自己的消息，不拼接各封邮件的异常文本
 * （JavaMail 的异常文本会回显收件地址）。
 */
final class MailSendException extends MailException {

    private final transient Map<Object, Exception> failedMessages;

    MailSendException(String msg) {
        this(msg, null);
    }

    MailSendException(String msg, Throwable cause) {
        super(msg, cause);
        this.failedMessages = new LinkedHashMap<>();
    }

    MailSendException(String msg, Throwable cause, Map<Object, Exception> failedMessages) {
        super(msg, cause);
        this.failedMessages = new LinkedHashMap<>(failedMessages);
    }

    MailSendException(Map<Object, Exception> failedMessages) {
        this(null, null, failedMessages);
    }

    /** 失败的邮件 → 对应的异常。 */
    Map<Object, Exception> getFailedMessages() {
        return failedMessages;
    }

    Exception[] getMessageExceptions() {
        return failedMessages.values().toArray(new Exception[0]);
    }
}
