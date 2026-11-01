package com.yuanyuan.events.cs;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 工单结案：通知发结案与满意度邀请、report。bizNo = caseNo。
 */
public record CaseResolved(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String caseNo,
        String type,
        long requesterId,
        String requesterType,
        String resolutionCode,
        long firstResponseSeconds,
        long resolveSeconds,
        boolean slaBreached)
        implements DomainEvent {}
