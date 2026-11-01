package com.yuanyuan.trade.api;

/** 资金状态，由退款账本驱动；交付后全额退款只改它、主状态不变（设计名 RefundStatus，与 payment.api.RefundStatus 重名，改名 OrderRefundStatus，变更 #22）。 */
public enum OrderRefundStatus {
    NONE,
    PARTIAL,
    FULL
}
