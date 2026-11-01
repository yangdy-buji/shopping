package com.yuanyuan.events.cs;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 客服工单受理：通知发受理回执（在线对话渠道不发）、report。bizNo = caseNo。
 *
 * @param type CaseType 名称
 * @param requesterId 买家或商家 ID；权利人与访客为 0（联系方式不进事件）
 */
public record CaseCreated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String caseNo,
        String type,
        String subType,
        String channel,
        String requesterType,
        long requesterId,
        String orderNo,
        long sellerId,
        String priority)
        implements DomainEvent {}
