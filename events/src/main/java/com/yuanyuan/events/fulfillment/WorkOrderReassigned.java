package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 技师爽约或资质失效改派（bizNo = 工单号）：通知买家。manual = true 表示自动改派失败、转人工。 */
public record WorkOrderReassigned(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String reason,
        int reassignCount,
        boolean manual)
        implements DomainEvent {}
