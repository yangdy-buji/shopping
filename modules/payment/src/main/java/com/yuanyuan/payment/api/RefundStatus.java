package com.yuanyuan.payment.api;

/** 退款单状态。 */
public enum RefundStatus {
    PROCESSING,
    SUCCEEDED,
    FAILED,
    OFFLINE_PENDING,
    OFFLINE_DONE
}
