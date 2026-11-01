package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 轨迹异常（failure / error / cancelled）：交易写 LOGISTICS_EXCEPTION 暂停；转客服；通知买家。bizNo = packageNo。
 */
public record LogisticsException(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        String packageNo,
        String rawCode,
        String description)
        implements DomainEvent {}
