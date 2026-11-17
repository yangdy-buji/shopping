package com.yuanyuan.events.fulfillment;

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
        implements DomainEvent {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public ReshipDeliveryShipped {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A5 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；本模块发事件一律传单据上的业务身份。A7 删除。 */
    public ReshipDeliveryShipped(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String aftersaleNo,
            String orderNo,
            long buyerId,
            String deliveryNo,
            List<String> trackingNos) {
        this(eventId, bizNo, occurredAt, aftersaleNo, orderNo, buyerId, deliveryNo, trackingNos, "");
    }
}
