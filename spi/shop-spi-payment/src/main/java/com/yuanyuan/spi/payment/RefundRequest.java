package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;
import java.util.Map;

/**
 * @param attemptNo 幂等键，每次渠道请求新建
 * @param channelChargeId 渠道扣款号（Stripe charge、PayPal capture）；PayPal 为空时包按订单查 capture
 * @param split 要退的子单（契约 1.5，#1070）；普通支付为空
 */
public record RefundRequest(
        String attemptNo,
        String refundNo,
        String channelPaymentId,
        String channelChargeId,
        Money amount,
        String reason,
        Map<String, String> metadata,
        SplitRef split) {

    /** 契约 1.0 的形状：不是合单支付的子单。 */
    public RefundRequest(
            String attemptNo,
            String refundNo,
            String channelPaymentId,
            String channelChargeId,
            Money amount,
            String reason,
            Map<String, String> metadata) {
        this(attemptNo, refundNo, channelPaymentId, channelChargeId, amount, reason, metadata, null);
    }
}
