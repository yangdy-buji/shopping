package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 失败终态（买家第二次爽约、现场不具备条件、无产能；bizNo = 工单号）：售后建联动售后单退服务费；技师爽约走改派，不发本事件。feePaid：服务行有实付（INCLUDED 单价 0 时为 false，邮件不说退费；旧事件为空按 true，变更 iteration-5 #336）。 */
public record WorkOrderFailed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        long itemId,
        long parentItemId,
        String failReason,
        String redoOf,
        Boolean feePaid)
        implements DomainEvent {}
