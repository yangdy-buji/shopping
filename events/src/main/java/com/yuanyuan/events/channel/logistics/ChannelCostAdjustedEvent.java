package com.yuanyuan.events.channel.logistics;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 承运商复核重量或尺寸后的补收（EasyPost shipment.invoice.updated）；履约记入 package.cost_adjustment 并发 ShippingLabelCharged（ADJUSTMENT）。bizNo = providerShipmentId。
 *
 * @param adjustment 补收为正、退回为负
 */
public record ChannelCostAdjustedEvent(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String provider,
        String channelEventId,
        String providerShipmentId,
        String trackingNo,
        Money adjustment,
        String reason,
        long inboxId)
        implements DomainEvent {}
