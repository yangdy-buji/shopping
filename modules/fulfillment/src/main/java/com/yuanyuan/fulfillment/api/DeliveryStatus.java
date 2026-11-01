package com.yuanyuan.fulfillment.api;

/** 发货单状态（设计在 fulfillment.domain，api 视图引用故放 api）。PENDING_SELLER_SHIP 为商家配送待发货。 */
public enum DeliveryStatus {
    PENDING_LABEL,
    PENDING_SELLER_SHIP,
    LABELED,
    PARTIALLY_SHIPPED,
    SHIPPED,
    DELIVERED,
    INTERCEPTED,
    CANCELLED
}
