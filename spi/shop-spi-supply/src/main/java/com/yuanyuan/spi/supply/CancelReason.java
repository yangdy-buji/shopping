package com.yuanyuan.spi.supply;

/** 平台取消供应商订单的原因。 */
public enum CancelReason {
    /** 买家取消或退款。 */
    CUSTOMER_REQUEST,
    /** 风控拦截。 */
    FRAUD_RISK,
    /** 换了货源。 */
    SOURCE_SWITCHED,
    /** 改址无法在供应商侧完成，取消重下。 */
    ADDRESS_CHANGE,
    OTHER
}
