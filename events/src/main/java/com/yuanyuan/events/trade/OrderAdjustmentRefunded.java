package com.yuanyuan.events.trade;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 订单价格调整类退款成功（一期只有改地址差额）：结算据此记账。bizNo = orderNo。
 *
 * @param adjustType ADDRESS_CHANGE
 */
public record OrderAdjustmentRefunded(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String parentOrderNo,
        long sellerId,
        String adjustType,
        String adjustNo,
        String refundNo,
        List<AdjustmentSplit> splits)
        implements DomainEvent {}
