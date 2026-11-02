package com.yuanyuan.trade.api;

/** 资金状态，由退款账本驱动；交付后全额退款只改它、主状态不变（设计名 RefundStatus，与 payment.api.RefundStatus 重名，改名 OrderRefundStatus，变更 #22）。 */
public enum OrderRefundStatus {
    NONE,
    PARTIAL,
    FULL,
    /**
     * 拒付扣回（迭代 4 追加，变更 iteration-4 #135）：拒付败诉 / 接受后取消的未出库子单，钱由发卡行退回买家、不经售后退款；
     * refunded_amount 仍按退款账本，拒付扣回金额见 trade_order_dispute。
     */
    CHARGEBACK
}
