package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 商家配送发货后无揽收：REMIND（72h）提醒商家；SUSPECTED_FAKE（120h）疑似虚假发货，售后写免审资格、计入商家考核。bizNo = deliveryNo。
 *
 * @param stage REMIND / SUSPECTED_FAKE
 */
public record TrackingNotActivated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        long sellerId,
        String deliveryNo,
        String stage,
        Instant shippedAt,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public TrackingNotActivated {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
