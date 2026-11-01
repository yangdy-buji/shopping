package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * FTC：延迟超期且买家未同意或买家选择取消（reason = DELAY_NOT_CONSENTED / BUYER_DECLINED）；商家配送超期 5 天仍未发货（SELLER_OVERDUE）。
 * 售后建 SYSTEM 的 REFUND_ONLY_UNSHIPPED（system_trigger = SHIPMENT_DELAY）并走拦截。bizNo = deliveryNo。
 */
public record ShipmentCancelRequired(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        List<LineQuantity> lines,
        String reason)
        implements DomainEvent {}
