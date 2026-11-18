package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/** 拒付查询结果；status 为渠道状态原文（PayPal 已归一为 Stripe 同口径词汇）。 */
public record DisputeDetails(
        String channelDisputeId,
        String channelChargeId,
        String channelPaymentId,
        String status,
        Money amount,
        String reason,
        Instant evidenceDueBy,
        List<DisputeFunds> funds) {}
