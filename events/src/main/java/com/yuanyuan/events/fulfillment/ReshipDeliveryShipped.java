package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 补发单已出库：售后 RESHIPPING → RESHIPPED；通知买家。bizNo = aftersaleNo。
 */
public record ReshipDeliveryShipped(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String orderNo,
        long buyerId,
        String deliveryNo,
        List<String> trackingNos,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public ReshipDeliveryShipped {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
