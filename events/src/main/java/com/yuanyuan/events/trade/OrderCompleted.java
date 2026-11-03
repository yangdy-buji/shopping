package com.yuanyuan.events.trade;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.DeliveryBy;
import java.time.Instant;
import java.util.List;

/**
 * 子单内部完成（签收 + N 天、承诺送达上限 + 缓冲或运营代完成）：评价资格、搜索销量、report、settlement（二期放款时点）。bizNo = orderNo。
 *
 * @param completeType CompleteType 名称
 * @param deliveryBy 虚拟子单为空
 * @param deliveredAt 无签收轨迹为空
 */
public record OrderCompleted(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String parentOrderNo,
        long userId,
        long sellerId,
        String completeType,
        Instant completedAt,
        DeliveryBy deliveryBy,
        Instant deliveredAt,
        List<OrderLineBrief> lines)
        implements DomainEvent {}
