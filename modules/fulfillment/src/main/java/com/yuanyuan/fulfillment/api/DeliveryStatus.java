package com.yuanyuan.fulfillment.api;

/** 发货单状态（设计在 fulfillment.domain，api 视图引用故放 api）。PENDING_SELLER_SHIP 为商家配送待发货；PENDING_PROVIDER_PICKUP 为送装一体待服务方到仓提货（不打单、不参与自动打单与 FTC 延迟通知，变更 iteration-5 #124）。 */
public enum DeliveryStatus {
    PENDING_LABEL,
    PENDING_SELLER_SHIP,
    PENDING_PROVIDER_PICKUP,
    LABELED,
    PARTIALLY_SHIPPED,
    SHIPPED,
    DELIVERED,
    INTERCEPTED,
    CANCELLED
}
