package com.yuanyuan.trade.api;

/** 结算会话入口（设计在 trade.domain.checkout，CreateSessionCommand 引用故放 api）。 */
public enum CheckoutSource {
    FROM_CART,
    BUY_NOW,
    REORDER
}
