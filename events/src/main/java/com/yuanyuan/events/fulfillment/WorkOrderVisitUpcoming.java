package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.time.LocalDate;

/** 上门前一天提醒（bizNo = 工单号，变更 iteration-5 #133）。 */
public record WorkOrderVisitUpcoming(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        LocalDate date,
        String windowCode,
        String timeZone)
        implements DomainEvent {}
