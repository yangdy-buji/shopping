package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 补发已出库：通知买家；二期结算按责任方记补发成本。bizNo = aftersaleNo。
 */
public record AftersaleReshipped(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String orderNo,
        long userId,
        long sellerId,
        String reshipDeliveryNo,
        List<ReshipLineBrief> lines,
        String responsibility)
        implements DomainEvent {}
