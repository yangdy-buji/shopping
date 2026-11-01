package com.yuanyuan.events.trade;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 登录购物车删行（trade-events）。订阅：report、notification（取消弃购提醒）。bizNo = userId。
 *
 * @param reason BUYER / ORDERED / CLEARED
 */
public record CartItemRemoved(
        String eventId, String bizNo, Instant occurredAt, long userId, String lineKey, long offerId, String reason)
        implements DomainEvent {}
