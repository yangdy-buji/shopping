package com.yuanyuan.events.promotion;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 券到期前 3 天（定时任务）：通知提醒（遵循营销通知偏好）。bizNo = couponId。
 */
public record CouponExpiring(
        String eventId, String bizNo, Instant occurredAt, long couponId, long buyerId, String name, Instant validTo)
        implements DomainEvent {}
