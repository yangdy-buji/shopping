package com.yuanyuan.spi.messaging;

/** 消息契约的标准原因码（{@link SendOutcome.Rejected#reasonCode()}）。 */
public final class MessagingReasons {

    /** 供应商明确拒绝（SMTP 5xx、收件地址无效、邮件构造错）：终态，平台记 FAILED（错误码 CHANNEL_EMAIL_REJECTED）。 */
    public static final String REJECTED = "REJECTED";

    /** 回调验签失败、时间戳超出容忍窗口、签名密钥未配置或请求体不是回调事件（契约 1.1，回调端口抛 {@code INVALID_REQUEST} 时带它）。 */
    public static final String FEEDBACK_SIGNATURE_INVALID = "FEEDBACK_SIGNATURE_INVALID";

    private MessagingReasons() {}
}
