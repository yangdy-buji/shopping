package com.yuanyuan.aftersale.api;

/** SYSTEM 发起时的来源（aftersale_order.system_trigger）；BUYER_CANCEL_REQUEST 为冷静期后的申请取消（变更 #24）。 */
public enum SystemTrigger {
    LINKED_SERVICE,
    RETURN_TO_SENDER,
    PACKAGE_LOST,
    SHIPMENT_DELAY,
    PRODUCT_RECALL,
    WORK_ORDER_FAILED,
    SCHEDULE_EXPIRED,
    BUYER_CANCEL_IN_COOLING,
    BUYER_CANCEL_REQUEST,
    EARLY_FRAUD_WARNING
}
