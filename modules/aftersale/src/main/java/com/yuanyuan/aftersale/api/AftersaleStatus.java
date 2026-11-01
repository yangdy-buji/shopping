package com.yuanyuan.aftersale.api;

/** 售后单状态（迁移表在 aftersale.domain，api 只给枚举）；INTERVENING 平台介入为二期。 */
public enum AftersaleStatus {
    INTERCEPTING,
    WAIT_SELLER_AUDIT,
    WAIT_BUYER_RETURN,
    WAIT_SELLER_RECEIVE,
    REJECTED,
    INTERVENING,
    REFUNDING,
    REFUNDED,
    RESHIPPING,
    RESHIPPED,
    CLOSED
}
