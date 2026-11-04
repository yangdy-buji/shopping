package com.yuanyuan.events.fulfillment;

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
        Instant respondedAt)
        implements DomainEvent {}
