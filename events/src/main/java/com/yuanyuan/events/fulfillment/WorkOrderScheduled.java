package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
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
        String serviceType,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public WorkOrderScheduled {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
