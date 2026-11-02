package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 早期欺诈预警（payment-events；Stripe radar.early_fraud_warning.created）。订阅：交易（子单未出库发 OrderCancelRequested(EARLY_FRAUD_WARNING)，
 * 由售后建系统售后单先拦截后退款；已出库转人工复核）。bizNo = 渠道预警号。
 *
 * @param warningId 渠道预警号（Stripe issfr_…）
 * @param fraudType 如 made_with_stolen_card / unauthorized_use_of_card
 */
public record EarlyFraudWarningReceived(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String payNo,
        String parentOrderNo,
        String txnNo,
        String warningId,
        String fraudType)
        implements DomainEvent {}
