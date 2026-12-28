package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 自提单已备好，可以取货（变更 cn-#144）；bizNo = deliveryNo。restarted = true 表示售后或争议结束后重新起算保留期。不带取货码。
 *
 * @param holdUntil 最晚取货时间
 */
public record PickupReady(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        String storeName,
        Instant holdUntil,
        boolean restarted,
        String bizCode)
        implements DomainEvent, BizCoded {
    public PickupReady {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
