package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 异常后恢复正常轨迹：交易解除 LOGISTICS_EXCEPTION 暂停。bizNo = packageNo。
 */
public record PackageTrackingRecovered(
        String eventId, String bizNo, Instant occurredAt, String orderNo, String packageNo) implements DomainEvent {}
