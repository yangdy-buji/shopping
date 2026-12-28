package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 自提单过了最晚取货时间仍未取：不退款，通知买家尽快来取，店员电话催领（变更 cn-#144）；bizNo = deliveryNo，每个保留期只发一次。 */
public record PickupOverdue(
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
    public PickupOverdue {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
