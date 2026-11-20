package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 买家回复延迟通知或视为同意（response = CONSENT / CANCEL / DEEMED）。状态已在 DelayService 同事务写完，事件只作审计，一期无消费方（iteration-5 #173）。bizNo = deliveryNo。
 */
public record DelayNoticeResponded(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        int seq,
        String response,
        Instant respondedAt,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public DelayNoticeResponded {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
