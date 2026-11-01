package com.yuanyuan.events.promotion;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 活动或券模板预算用到 80% 与 100%：运营告警。bizNo = refType:refId。
 *
 * @param refType PROMOTION / COUPON_TEMPLATE / PROMO_CODE
 */
public record BudgetAlert(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String refType,
        long refId,
        Money budget,
        Money used,
        int percent)
        implements DomainEvent {}
