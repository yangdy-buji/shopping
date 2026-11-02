package com.yuanyuan.fulfillment.domain;

/** 履约单状态（fulfillment_order.status 存字符串）：一期实物履约建单即 IN_PROGRESS，子单全部签收或结束后 FULFILLED。 */
public enum FulfillmentOrderStatus {
    PENDING,
    IN_PROGRESS,
    FULFILLED,
    FAILED
}
