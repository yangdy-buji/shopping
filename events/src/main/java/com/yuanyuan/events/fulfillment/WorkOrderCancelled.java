package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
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
        Boolean feePaid,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public WorkOrderCancelled {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
