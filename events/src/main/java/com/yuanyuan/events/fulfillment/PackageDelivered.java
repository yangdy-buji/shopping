package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 行级签收：交易按行记 signed_at，售后期按行起算。bizNo = packageNo。
 */
public record PackageDelivered(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        String packageNo,
        List<Long> itemIds,
        Instant deliveredAt)
        implements DomainEvent {}
