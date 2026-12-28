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
    EARLY_FRAUD_WARNING,
    /** 服务券到期，按“过期自动退”策略退未用次数（迭代 5 切片 5A）。 */
    VOUCHER_EXPIRED,
    /** 自提单到期未取（变更 cn-#144）。 */
    PICKUP_EXPIRED,
    /** 自提单门店无法备货（变更 cn-#144）。 */
    PICKUP_UNAVAILABLE
}
