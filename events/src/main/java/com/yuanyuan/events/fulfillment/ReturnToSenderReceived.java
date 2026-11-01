package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 仓库扫到退回包裹：售后建 SYSTEM 仅退款单（地址原因可选免费重发），商品按可售状态回补。bizNo = packageNo。
 *
 * @param returnReason ADDRESS / REFUSED / UNCLAIMED / OTHER
 */
public record ReturnToSenderReceived(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String deliveryNo,
        String packageNo,
        long warehouseId,
        List<LineQuantity> lines,
        String returnReason)
        implements DomainEvent {}
