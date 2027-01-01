package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 同城即时配送一直没人接单（变更 cn-#170）；bizNo = deliveryNo，不含收货人信息。门店重叫后仍没人接单会再发，通知侧一单只发一次。 */
public record InstantRiderDelayed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        String storeName,
        String bizCode)
        implements DomainEvent, BizCoded {
    public InstantRiderDelayed {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
