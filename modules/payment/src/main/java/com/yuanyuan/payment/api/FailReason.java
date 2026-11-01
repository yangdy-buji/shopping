package com.yuanyuan.payment.api;

/** 支付失败原因（与 channel-payment.api.FailReason 同值，由本模块映射）。 */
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
