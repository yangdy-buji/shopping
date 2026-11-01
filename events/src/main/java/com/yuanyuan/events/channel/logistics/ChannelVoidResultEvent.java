package com.yuanyuan.events.channel.logistics;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 面单作废（退费）的异步结果；履约更新 package.void_status，REFUNDED 发 ShippingLabelCharged（VOID_REFUND），REJECTED 告警核查包裹去向。bizNo = providerShipmentId。
 *
 * @param voidStatus VoidStatus 名称：SUBMITTED / REFUNDED / REJECTED
 */
public record ChannelVoidResultEvent(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String provider,
        String channelEventId,
        String providerShipmentId,
        String voidStatus,
        String message,
        long inboxId)
        implements DomainEvent {}
