package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;

/**
 * 渠道支付查询结果。
 *
 * @param channelChargeId Stripe charge / PayPal capture
 * @param fee 收款手续费（有则给）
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
        String channelCustomerId) {}
