package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 按行拦截结果（interceptDelivery 同步确定后立即发出；3PL 等 WMS 回执后发出）。订阅：aftersale（成功行进入退款，失败行移出售后单）。bizNo = aftersaleNo。
 */
public record InterceptResult(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String aftersaleNo,
        List<InterceptLineOutcome> lines)
        implements DomainEvent {}
