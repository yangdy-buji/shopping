package com.yuanyuan.events.cs;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 投诉判定：notification、report；二期 settlement（建议罚款）、merchant（商家考核）。bizNo = caseNo。
 *
 * @param ruling SUPPORT_COMPLAINANT / REJECT
 * @param suggestedPenalty 二期，可空
 */
public record ComplaintRuled(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String caseNo,
        long sellerId,
        Long offerId,
        String ruling,
        List<Disposition> dispositions,
        Money suggestedPenalty)
        implements DomainEvent {}
