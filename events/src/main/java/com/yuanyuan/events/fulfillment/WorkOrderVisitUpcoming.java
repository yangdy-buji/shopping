package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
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
        String timeZone,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public WorkOrderVisitUpcoming {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
