package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.DeliveryBy;
import java.time.Instant;

/**
 * 包裹首条揽收轨迹（每张发货单只发一次）：trade 对商家配送按揽收时间设 auto_complete_at；aftersale 撤销疑似虚假发货的免审资格。bizNo = deliveryNo。
 */
public record ShipmentPickedUp(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String deliveryNo,
        String packageNo,
        DeliveryBy deliveryBy,
        Instant pickedUpAt)
        implements DomainEvent {}
