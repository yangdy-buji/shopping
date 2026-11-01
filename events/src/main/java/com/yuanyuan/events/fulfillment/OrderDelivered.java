package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 子单全部发货单签收：交易 auto_complete_at = min(当前值, 签收 + N 天)；settlement 在收入确认切换为签收时点时据此转收入（用户决定 #2）；notification 发签收邮件。bizNo = orderNo。
 */
public record OrderDelivered(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String parentOrderNo,
        long buyerId,
        long sellerId,
        Instant deliveredAt)
        implements DomainEvent {}
