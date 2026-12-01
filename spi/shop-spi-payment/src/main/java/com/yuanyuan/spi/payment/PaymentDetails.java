package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;

/**
 * 渠道支付查询结果。
 *
 * @param channelChargeId Stripe charge / PayPal capture
 * @param fee 收款手续费（有则给）
 * @param cardChecks 最近一次扣款的卡校验结果（AVS / CVC / 3DS，变更 iteration-5 #805）；渠道没有给时为空。可选字段：不填的接入包行为不变
 */
public record PaymentDetails(
        String channelPaymentId,
        PaymentStatus status,
        Money amount,
        Money amountReceived,
        String channelChargeId,
        String balanceTxnId,
        String channelFailCode,
        FailReason failReason,
        MethodPreview paymentMethod,
        Money fee,
        String channelCustomerId,
        CardChecks cardChecks) {

    /** 契约 1.0 的构造器（无卡校验结果），保持接入包源码与二进制兼容。 */
    public PaymentDetails(
            String channelPaymentId,
            PaymentStatus status,
            Money amount,
            Money amountReceived,
            String channelChargeId,
            String balanceTxnId,
            String channelFailCode,
            FailReason failReason,
            MethodPreview paymentMethod,
            Money fee,
            String channelCustomerId) {
        this(
                channelPaymentId,
                status,
                amount,
                amountReceived,
                channelChargeId,
                balanceTxnId,
                channelFailCode,
                failReason,
                paymentMethod,
                fee,
                channelCustomerId,
                null);
    }
}
