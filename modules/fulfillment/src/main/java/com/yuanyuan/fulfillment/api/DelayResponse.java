package com.yuanyuan.fulfillment.api;

/** 买家对延迟通知的回复（BuyerFulfillmentApi.respondDelayNotice）：CONSENT 同意等待、CANCEL 取消并全额退款。 */
public enum DelayResponse {
    CONSENT,
    CANCEL
}
