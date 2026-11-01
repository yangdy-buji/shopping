package com.yuanyuan.aftersale.api;

/** 售后类型；服务行的 UNSHIPPED = 未履约；RESHIP 金额为 0。 */
public enum AftersaleType {
    REFUND_ONLY_UNSHIPPED,
    REFUND_ONLY_SHIPPED,
    RETURN_REFUND,
    RESHIP
}
