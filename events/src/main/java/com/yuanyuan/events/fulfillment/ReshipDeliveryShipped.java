package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 补发单已出库：售后 RESHIPPING → RESHIPPED；通知买家。bizNo = aftersaleNo。
 */
public record ReshipDeliveryShipped(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String orderNo,
        long buyerId,
        String deliveryNo,
        List<String> trackingNos)
        implements DomainEvent {}
