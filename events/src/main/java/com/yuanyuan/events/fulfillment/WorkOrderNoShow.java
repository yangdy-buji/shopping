package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 买家第一次爽约（bizNo = 工单号）：工单回到待预约，通知买家重新预约。 */
public record WorkOrderNoShow(
        String eventId, String bizNo, Instant occurredAt, String orderNo, long buyerId, int noShowCount, String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public WorkOrderNoShow {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
