package com.yuanyuan.spi.payment;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/** 标准化渠道事件（与平台 ChannelEventView 同口径，不带 provider：平台按调用的提供方补上）。 */
public record PaymentEvent(
        String eventId,
        EventType type,
        String rawType,
        String channelPaymentId,
        String channelChargeId,
        String channelRefundId,
        String channelDisputeId,
        String balanceTxnId,
        Money amount,
        Money fee,
        String channelFailCode,
        FailReason failReason,
        Instant occurredAt,
        String disputeStatus,
        String disputeReason,
        Instant evidenceDueBy,
        String warningId,
        String fraudType,
        List<DisputeFunds> disputeFunds) {

    public PaymentEvent {
        disputeFunds = disputeFunds == null ? List.of() : List.copyOf(disputeFunds);
    }

    /** 支付与退款事件（没有拒付与欺诈预警字段）。 */
    public PaymentEvent(
            String eventId,
            EventType type,
            String rawType,
            String channelPaymentId,
            String channelChargeId,
            String channelRefundId,
            String channelDisputeId,
            String balanceTxnId,
            Money amount,
            Money fee,
            String channelFailCode,
            FailReason failReason,
            Instant occurredAt) {
        this(
                eventId,
                type,
                rawType,
                channelPaymentId,
                channelChargeId,
                channelRefundId,
                channelDisputeId,
                balanceTxnId,
                amount,
                fee,
                channelFailCode,
                failReason,
                occurredAt,
                null,
                null,
                null,
                null,
                null,
                List.of());
    }
}
