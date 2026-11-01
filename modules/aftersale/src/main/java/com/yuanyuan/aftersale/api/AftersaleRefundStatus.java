package com.yuanyuan.aftersale.api;

/** 售后单的退款状态（aftersale_order.refund_status）；OFFLINE_PENDING = 渠道最终失败，转线下退款（设计名 refund_status，与 payment.api.RefundStatus 区分）。 */
public enum AftersaleRefundStatus {
    PROCESSING,
    SUCCEEDED,
    FAILED,
    OFFLINE_PENDING
}
