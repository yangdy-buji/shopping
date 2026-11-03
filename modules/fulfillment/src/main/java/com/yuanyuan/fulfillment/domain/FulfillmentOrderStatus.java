package com.yuanyuan.fulfillment.domain;

/** 履约单状态（fulfillment_order.status 存字符串）：一期实物履约建单即 IN_PROGRESS，子单全部签收或结束后 FULFILLED。 */
public enum FulfillmentOrderStatus {
    PENDING,
    IN_PROGRESS,
    FULFILLED,
    FAILED,
    /** 虚拟子单部分权益已撤销（退款）：迭代 5 切片 5A。 */
    PARTIALLY_REVOKED,
    /** 虚拟子单全部权益已撤销，或发放前取消。 */
    REVOKED
}
