package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.time.LocalDate;

/** 预约或改约成功（bizNo = 工单号）：通知买家。timeZone 为服务地时区。 */
public record WorkOrderScheduled(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        long itemId,
        LocalDate date,
        String windowCode,
        String timeZone,
        boolean reschedule,
        String serviceType)
        implements DomainEvent {}
