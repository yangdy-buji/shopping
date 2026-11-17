package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 已打单（自动或人工）：买家端可显示“已打单，等待揽收”（可配置是否展示运单号）。订阅：notification。bizNo = deliveryNo。
 */
public record DeliveryLabeled(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        String packageNo,
        String carrierCode,
        String trackingNo,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public DeliveryLabeled {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
