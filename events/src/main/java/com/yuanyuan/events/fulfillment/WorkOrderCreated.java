package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 服务工单已创建（bizNo = 工单号；迭代 6 切片 6A）。交易据此置 SERVICE_PENDING（biz_no = 工单号）。redoOf 非空为返工单。 */
public record WorkOrderCreated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long itemId,
        long parentItemId,
        String serviceType,
        String status,
        String redoOf,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public WorkOrderCreated {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
