package com.yuanyuan.payment.api;

/** 退款方式：ONLINE 原路退回；OFFLINE 永久失败后转线下（支票或银行转账）。 */
public enum RefundMethod {
    ONLINE,
    OFFLINE
}
