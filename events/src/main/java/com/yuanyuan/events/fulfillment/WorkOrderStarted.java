package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 开工（DISPATCHED → IN_PROGRESS，bizNo = 工单号）：此后不可取消、不可自助改约。 */
public record WorkOrderStarted(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long itemId,
        String serviceType,
        Instant startedAt,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public WorkOrderStarted {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
