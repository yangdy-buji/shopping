package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 买家第一次爽约（bizNo = 工单号）：工单回到待预约，通知买家重新预约。 */
public record WorkOrderNoShow(
        String eventId, String bizNo, Instant occurredAt, String orderNo, long buyerId, int noShowCount)
        implements DomainEvent {}
