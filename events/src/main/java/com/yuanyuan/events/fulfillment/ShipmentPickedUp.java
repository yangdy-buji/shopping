package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.DeliveryBy;
import java.time.Instant;

/**
 * 包裹首条揽收轨迹（每张发货单只发一次）：trade 对商家配送按揽收时间设 auto_complete_at；aftersale 撤销疑似虚假发货的免审资格。bizNo = deliveryNo。
 */
public record ShipmentPickedUp(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String deliveryNo,
        String packageNo,
        DeliveryBy deliveryBy,
        Instant pickedUpAt,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public ShipmentPickedUp {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
