package com.yuanyuan.events.trade;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 商品被封禁时已付款未出库的子单：售后建 initiator = SYSTEM 的 REFUND_ONLY_UNSHIPPED 并走拦截。bizNo = orderNo。
 */
public record OrderRecallRefundRequired(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long userId,
        long sellerId,
        List<Long> offerIds,
        List<Long> itemIds,
        String reason)
        implements DomainEvent {}
