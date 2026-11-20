package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * FTC：延迟超期且买家未同意或买家选择取消（reason = DELAY_NOT_CONSENTED / BUYER_DECLINED）；商家配送超期 5 天仍未发货（SELLER_OVERDUE）。
 * 售后建 SYSTEM 的 REFUND_ONLY_UNSHIPPED（system_trigger = SHIPMENT_DELAY）并走拦截。bizNo = deliveryNo。
 */
public record ShipmentCancelRequired(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        List<LineQuantity> lines,
        String reason,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public ShipmentCancelRequired {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
