package com.yuanyuan.events.promotion;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 券到期前 3 天（定时任务）：通知提醒。bizNo = couponId。
 *
 * @param source 券来源（promotion CouponSource 名称）：COMPENSATION（客服赔付、退款补发）按交易类提醒，其余按营销（变更 iteration-5 #552）；旧事件为空按营销
 */
public record CouponExpiring(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long couponId,
        long buyerId,
        String name,
        Instant validTo,
        String source)
        implements DomainEvent {

    public CouponExpiring(
            String eventId,
            String bizNo,
            Instant occurredAt,
            long couponId,
            long buyerId,
            String name,
            Instant validTo) {
        this(eventId, bizNo, occurredAt, couponId, buyerId, name, validTo, null);
    }
}
