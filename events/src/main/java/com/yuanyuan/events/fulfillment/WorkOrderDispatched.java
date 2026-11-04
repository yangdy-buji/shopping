package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 已派给服务方（bizNo = 工单号）：地址此后才对服务方开放。 */
public record WorkOrderDispatched(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        long providerId,
        Long technicianId)
        implements DomainEvent {}
