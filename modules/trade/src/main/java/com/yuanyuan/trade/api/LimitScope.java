package com.yuanyuan.trade.api;

/** 限购范围，只对 GOODS 行生效（设计在 trade.domain.limit，PurchaseLimitApi 引用故放 api）。 */
public enum LimitScope {
    GLOBAL,
    CATEGORY,
    PRODUCT,
    OFFER
}
