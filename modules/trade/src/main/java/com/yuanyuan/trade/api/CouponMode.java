package com.yuanyuan.trade.api;

/** 结算会话选券模式：AUTO 自动选最优 / MANUAL 买家手选 / NONE 不用券（设计在 domain，SetCouponMode 操作引用故放 api）。 */
public enum CouponMode {
    AUTO,
    MANUAL,
    NONE
}
