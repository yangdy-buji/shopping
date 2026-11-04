package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 完工（bizNo = 工单号）：交易解除 SERVICE_PENDING；送装一体同时发 PackageDelivered。 */
public record WorkOrderCompleted(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        long itemId,
        long parentItemId,
        String serviceType,
        Instant completedAt,
        String redoOf)
        implements DomainEvent {}
