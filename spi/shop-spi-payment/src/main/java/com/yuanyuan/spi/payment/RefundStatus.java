package com.yuanyuan.spi.payment;

/** 渠道退款状态（与平台 RefundChannelStatus 同名常量）。 */
public enum RefundStatus {
    PENDING,
    SUCCEEDED,
    FAILED,
    CANCELED
}
