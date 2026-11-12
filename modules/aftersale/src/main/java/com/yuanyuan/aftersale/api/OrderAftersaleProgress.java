package com.yuanyuan.aftersale.api;

/**
 * 子单上进行中的售后进度（买家订单详情的 “Cancellation in progress / Refund in progress”，变更 iteration-5 #743）。
 * 判定在售后（{@link AftersaleQueryApi#orderProgress}），接口层原样透传。
 */
public enum OrderAftersaleProgress {
    /** 付款后取消正在拦截发货（INTERCEPTING）。 */
    CANCELING,
    /** 退款处理中（REFUNDING，含渠道退款失败待重试 / 转线下退款）。 */
    REFUND_IN_PROGRESS
}
