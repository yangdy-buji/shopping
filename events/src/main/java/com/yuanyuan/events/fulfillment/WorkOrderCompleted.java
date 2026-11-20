package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 完工（bizNo = 工单号）：交易解除 SERVICE_PENDING；送装一体同时发 PackageDelivered。 */
public record WorkOrderCompleted(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        long itemId,
        long parentItemId,
        String serviceType,
        Instant completedAt,
        String redoOf,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public WorkOrderCompleted {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
