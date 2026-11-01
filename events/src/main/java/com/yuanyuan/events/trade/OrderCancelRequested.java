package com.yuanyuan.events.trade;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 付款后取消请求（事件目录 trade-events）：冷静期内一键取消（BUYER_CANCEL_IN_COOLING，免审）、冷静期后申请取消（BUYER_CANCEL_REQUEST）、早期欺诈预警（EARLY_FRAUD_WARNING）、
 * 客服代取消（OPS_CANCEL）。售后建系统“仅退款（未发货）”，先拦截后退款。bizNo = orderNo。
 *
 * @param reason CancelRequestReason 名称
 * @param requestNo 幂等：同一子单同一请求号只建一张售后单
 */
public record OrderCancelRequested(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String parentOrderNo,
        long userId,
        long sellerId,
        List<Long> itemIds,
        String reason,
        String requestNo)
        implements DomainEvent {}
