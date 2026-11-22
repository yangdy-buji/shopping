package com.yuanyuan.spi.supply;

/** 供应商余额流水类型（{@link PaymentPort#statement}，平台 SPI S9；小版本只加值不删）。 */
public enum WalletTxnType {
    /** 充值到账。 */
    RECHARGE,
    /** 采购付款扣款。 */
    ORDER_PAYMENT,
    /** 订单取消、少发等退回余额。 */
    REFUND,
    /** 索赔退款退回余额。 */
    CLAIM_REFUND,
    /** 供应商手工调整。 */
    ADJUSTMENT,
    /** 认不出的类型。 */
    OTHER
}
