package com.yuanyuan.events.cs;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 赔付单审批通过：通知（人工打款进入财务待办）、report。bizNo = compensationNo。
 */
public record CompensationApproved(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String compensationNo,
        String sourceType,
        long userId,
        Money amount,
        String bearer,
        String payoutMethod)
        implements DomainEvent {}
