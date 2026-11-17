package com.yuanyuan.spi.payment;

/** 失败原因（与平台同名常量）。 */
public enum FailReason {
    CARD_DECLINED,
    INSUFFICIENT_FUNDS,
    AUTH_FAILED,
    AUTH_REQUIRED,
    EXPIRED_CARD,
    RISK_BLOCKED,
    CHANNEL_ERROR,
    UNKNOWN
}
