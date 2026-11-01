package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 包裹出库（扫码出库或首次揽收，按 ship_trigger）：通知按包裹发发货邮件（含运单号与预计送达）。§5 事件目录有、履约页“领域事件”漏列（变更 #17）。bizNo = packageNo。
 */
public record PackageShipped(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String parentOrderNo,
        long buyerId,
        long sellerId,
        String deliveryNo,
        String packageNo,
        String carrierCode,
        String serviceLevel,
        String trackingNo,
        String trackingUrl,
        LocalDate estimatedDeliveryFrom,
        LocalDate estimatedDeliveryTo,
        Instant shippedAt,
        List<PackageLineBrief> lines)
        implements DomainEvent {}
