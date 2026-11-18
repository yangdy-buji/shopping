package com.yuanyuan.spi.messaging;

/** 消息契约的标准原因码（{@link SendOutcome.Rejected#reasonCode()}）。 */
public final class MessagingReasons {

    /** 供应商明确拒绝（SMTP 5xx、收件地址无效、邮件构造错）：终态，平台记 FAILED（错误码 CHANNEL_EMAIL_REJECTED）。 */
    public static final String REJECTED = "REJECTED";

    private MessagingReasons() {}
}
