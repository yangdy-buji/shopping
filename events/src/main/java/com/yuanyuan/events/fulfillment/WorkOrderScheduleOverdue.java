package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 签收后超过提醒点仍未预约（bizNo = 工单号）：提醒买家；签收后 60 天仍未预约则取消。overdueDays 为距签收的天数；firstNotice = true 是签收后的第一封“请预约”。feePaid 同 WorkOrderFailed。 */
public record WorkOrderScheduleOverdue(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        int overdueDays,
        boolean firstNotice,
        Boolean feePaid)
        implements DomainEvent {}
