package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.DeliveryBy;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 发货超期（ShipOverdueJob）：通知发延迟通知；商家配送另计入迟发率，售后写免审资格；客服按服务承诺规则生成赔付（一期关闭）。bizNo = deliveryNo。
 *
 * @param newShipBy 无法给出日期为空
 */
public record ShipmentDelayed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        long sellerId,
        String deliveryNo,
        Instant promisedShipBy,
        LocalDate newShipBy,
        DeliveryBy deliveryBy)
        implements DomainEvent {}
