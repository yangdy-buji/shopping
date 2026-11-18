package com.yuanyuan.plugin.messagingsmtp;

/** 鉴权失败（移植自 Spring {@code MailAuthenticationException}）。 */
final class MailAuthenticationException extends MailException {

    MailAuthenticationException(String msg) {
        super(msg);
    }

    MailAuthenticationException(Throwable cause) {
        super("Authentication failed", cause);
    }
}
