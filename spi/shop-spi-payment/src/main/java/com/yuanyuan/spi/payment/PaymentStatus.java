package com.yuanyuan.spi.payment;

/** 渠道支付状态（与平台 ChannelStatus 同名常量）。 */
public enum PaymentStatus {
    REQUIRES_PAYMENT_METHOD,
    REQUIRES_ACTION,
    PROCESSING,
    SUCCEEDED,
    FAILED,
    CANCELED
}
