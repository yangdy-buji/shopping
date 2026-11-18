package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;

/**
 * 平台向供应商付款的结果（{@link PaymentPort#pay}）。
 *
 * @param result 已付 / 已受理待确认 / 余额不足（平台转「待充值」）
 * @param amount 实付金额（余额不足时为应付）
 * @param supplierPaymentId 供应商侧付款流水号（没有时为空串）
 */
public record PaymentOutcome(Result result, Money amount, String supplierPaymentId) {

    public enum Result {
        PAID,
        PENDING,
        INSUFFICIENT_FUNDS
    }

    public PaymentOutcome {
        Models.required(result, "payment.result");
        Models.required(amount, "payment.amount");
        supplierPaymentId = Models.orEmpty(supplierPaymentId);
    }
}
