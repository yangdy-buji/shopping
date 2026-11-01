package com.yuanyuan.events.promotion;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 整单全额退款后券返还为可用（营销“退款规则”）；通知可选提醒、报表计实际优惠成本。§5 未列（变更 #27）。bizNo = couponId。
 */
public record CouponReturned(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long couponId,
        long buyerId,
        String parentOrderNo,
        String aftersaleNo)
        implements DomainEvent {}
