package com.yuanyuan.channel.payment.api;

/** 标准化失败原因（渠道失败码由 provider 映射）。payment.api 有同名枚举，由 payment 映射。 */
public enum FailReason {
    CARD_DECLINED,
    INSUFFICIENT_FUNDS,
    AUTH_FAILED,
    /** 代扣需买家在线验证。 */
    AUTH_REQUIRED,
    EXPIRED_CARD,
    RISK_BLOCKED,
    CHANNEL_ERROR,
    UNKNOWN
}
