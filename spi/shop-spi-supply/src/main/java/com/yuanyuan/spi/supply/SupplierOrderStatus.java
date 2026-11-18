package com.yuanyuan.spi.supply;

/** 供应商订单的标准状态；包负责从自家状态映射，原始状态码放在视图的 {@code rawStatus}。 */
public enum SupplierOrderStatus {
    SUBMITTING,
    AWAITING_PAYMENT,
    ACCEPTED,
    IN_FULFILLMENT,
    PARTIALLY_SHIPPED,
    SHIPPED,
    DELIVERED,
    CANCELLED,
    REJECTED;

    /** 不会再变化的状态。 */
    public boolean terminal() {
        return this == DELIVERED || this == CANCELLED || this == REJECTED;
    }
}
