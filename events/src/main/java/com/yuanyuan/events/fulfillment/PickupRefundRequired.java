package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 自提单须全额退款（变更 cn-#144）：售后建 SYSTEM 的 REFUND_ONLY_UNSHIPPED 并走拦截、回库、退款；bizNo = deliveryNo。
 *
 * @param reason EXPIRED（到期未取）/ UNAVAILABLE（无法备货）
 * @param unsellableItemIds 缺少或损坏的行，退款时不回可售库存
 */
public record PickupRefundRequired(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        long sellerId,
        String deliveryNo,
        String reason,
        List<Long> unsellableItemIds,
        String bizCode)
        implements DomainEvent, BizCoded {
    public PickupRefundRequired {
        unsellableItemIds = unsellableItemIds == null ? List.of() : List.copyOf(unsellableItemIds);
        bizCode = bizCode == null ? "" : bizCode;
    }
}
