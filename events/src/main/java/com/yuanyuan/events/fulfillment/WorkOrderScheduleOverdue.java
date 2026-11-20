package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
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
        Boolean feePaid,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public WorkOrderScheduleOverdue {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
