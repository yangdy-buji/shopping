package com.yuanyuan.spi.supply;

/** 平台向供应商付款的方式。 */
public enum PaymentMode {
    /** 预充值余额扣款（如 CJ）。 */
    PREPAID_WALLET,
    /** 按单支付（如 1688）。 */
    PAY_PER_ORDER,
    /** 账期（月结发票），不实现付款端口，账本记应付。 */
    CREDIT_TERMS,
    /** 线下（人工供应商）。 */
    OFFLINE
}
