package com.yuanyuan.aftersale.api;

/** 管理后台“售后处理（异常队列）”页签（管理后台 #11）：政策外与 INR 待审核、待验收与验收超时、补发、拦截失败、退款失败。 */
public enum AftersaleQueue {
    POLICY_REVIEW,
    NOT_RECEIVED_REVIEW,
    WAIT_INSPECT,
    RESHIP,
    INTERCEPT_FAILED,
    REFUND_FAILED,
    ALL
}
