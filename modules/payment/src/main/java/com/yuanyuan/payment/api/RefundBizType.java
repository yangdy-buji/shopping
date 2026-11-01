package com.yuanyuan.payment.api;

/**
 * 退款业务类型；biz_no 分别为售后单号、交易流水号（关单后到账）、交易流水号（重复支付）、改地址变更单号；唯一键 (biz_type, biz_no) 保证幂等。
 */
public enum RefundBizType {
    AFTERSALE,
    PAID_AFTER_CLOSED,
    DUPLICATE_PAYMENT,
    ADDRESS_CHANGE
}
