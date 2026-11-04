package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 开工（DISPATCHED → IN_PROGRESS，bizNo = 工单号）：此后不可取消、不可自助改约。 */
public record WorkOrderStarted(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long itemId,
        String serviceType,
        Instant startedAt)
        implements DomainEvent {}
