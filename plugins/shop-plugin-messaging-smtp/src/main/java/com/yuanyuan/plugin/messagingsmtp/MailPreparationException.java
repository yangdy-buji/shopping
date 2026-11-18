package com.yuanyuan.plugin.messagingsmtp;

/** 邮件构造失败（移植自 Spring {@code MailPreparationException}）：分类为终态。 */
final class MailPreparationException extends MailException {

    MailPreparationException(String msg) {
        super(msg);
    }

    MailPreparationException(String msg, Throwable cause) {
        super(msg, cause);
    }
}
