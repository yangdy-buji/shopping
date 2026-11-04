package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 工单取消（bizNo = 工单号）。cancelReason = SCHEDULE_EXPIRED / COMBINED_CANCELLED 时售后退服务费；交易解除 SERVICE_PENDING。feePaid 同 WorkOrderFailed。 */
public record WorkOrderCancelled(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        long itemId,
        String cancelReason,
        String redoOf,
        Boolean feePaid)
        implements DomainEvent {}
