package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;
import java.util.Map;

/**
 * @param attemptNo 幂等键，每次渠道请求新建
 * @param channelChargeId 渠道扣款号（Stripe charge、PayPal capture）；PayPal 为空时包按订单查 capture
 */
public record RefundRequest(
        String attemptNo,
        String refundNo,
        String channelPaymentId,
        String channelChargeId,
        Money amount,
        String reason,
        Map<String, String> metadata) {}
