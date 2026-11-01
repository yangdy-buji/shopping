package com.yuanyuan.events.promotion;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 赠品份数用尽：详情页标签改为“赠品已赠完”。bizNo = promotionId。
 */
public record GiftQuotaExhausted(
        String eventId, String bizNo, Instant occurredAt, long promotionId, List<Long> affectedOfferIds)
        implements DomainEvent {}
