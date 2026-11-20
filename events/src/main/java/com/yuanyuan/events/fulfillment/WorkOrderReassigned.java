package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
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
        boolean manual,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public WorkOrderReassigned {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
