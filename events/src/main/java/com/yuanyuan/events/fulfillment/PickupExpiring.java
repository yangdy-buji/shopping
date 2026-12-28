package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 自提单快到最晚取货时间，提醒买家（变更 cn-#144）；bizNo = deliveryNo，每个保留期只发一次。 */
public record PickupExpiring(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        String storeName,
        Instant holdUntil,
        String bizCode)
        implements DomainEvent, BizCoded {
    public PickupExpiring {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
