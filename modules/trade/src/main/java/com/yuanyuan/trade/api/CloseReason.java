package com.yuanyuan.trade.api;

/** 关单原因；迭代 2 用到 BUYER_CANCEL、PAY_TIMEOUT、OPS_CLOSE。迭代 4 追加 DISPUTE_LOST（拒付败诉 / 接受后取消未出库子单，变更 iteration-4 #130）。 */
public enum CloseReason {
    BUYER_CANCEL,
    PAY_TIMEOUT,
    OPS_CLOSE,
    ALL_REFUNDED,
    PRODUCT_BLOCKED,
    SUBSCRIPTION_TERMINATED,
    DISPUTE_LOST
}
