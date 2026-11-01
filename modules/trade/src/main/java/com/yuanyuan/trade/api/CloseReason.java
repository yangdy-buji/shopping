package com.yuanyuan.trade.api;

/** 关单原因；迭代 2 用到 BUYER_CANCEL、PAY_TIMEOUT、OPS_CLOSE。 */
public enum CloseReason {
    BUYER_CANCEL,
    PAY_TIMEOUT,
    OPS_CLOSE,
    ALL_REFUNDED,
    PRODUCT_BLOCKED,
    SUBSCRIPTION_TERMINATED
}
