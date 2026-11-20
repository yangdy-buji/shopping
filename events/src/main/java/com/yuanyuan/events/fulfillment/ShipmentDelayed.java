package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.DeliveryBy;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 发货超期（ShipOverdueJob）：通知发延迟通知；商家配送另计入迟发率，售后写免审资格；客服按服务承诺规则生成赔付（一期关闭）。bizNo = deliveryNo。
 *
 * @param newShipBy 无法给出日期为空
 */
public record ShipmentDelayed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        long sellerId,
        String deliveryNo,
        Instant promisedShipBy,
        LocalDate newShipBy,
        DeliveryBy deliveryBy,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public ShipmentDelayed {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
