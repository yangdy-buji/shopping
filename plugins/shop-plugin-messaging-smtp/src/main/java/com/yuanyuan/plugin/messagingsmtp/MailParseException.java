package com.yuanyuan.plugin.messagingsmtp;

/** 邮件解析失败（移植自 Spring {@code MailParseException}）：分类为终态。 */
final class MailParseException extends MailException {

    MailParseException(String msg) {
        super(msg);
    }

    MailParseException(String msg, Throwable cause) {
        super(msg, cause);
    }
}
