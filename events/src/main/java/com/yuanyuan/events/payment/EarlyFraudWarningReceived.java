package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 早期欺诈预警（payment-events；Stripe radar.early_fraud_warning.created）。订阅：交易（子单未出库发 OrderCancelRequested(EARLY_FRAUD_WARNING)，
 * 由售后建系统售后单先拦截后退款；已出库转人工复核）、用户（按账号记欺诈预警风险）。bizNo = 渠道预警号。
 *
 * @param warningId 渠道预警号（Stripe issfr_…）
 * @param fraudType 如 made_with_stolen_card / unauthorized_use_of_card
 * @param userId 付款买家（迭代 4 收尾追加，用户模块据此记欺诈预警风险，变更 iteration-4 #133），非买家付款为空
 */
public record EarlyFraudWarningReceived(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String payNo,
        String parentOrderNo,
        String txnNo,
        String warningId,
        String fraudType,
        Long userId)
        implements DomainEvent {

    /** 迭代 4 切片 2 的构造（无 userId）。 */
    public EarlyFraudWarningReceived(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String payNo,
            String parentOrderNo,
            String txnNo,
            String warningId,
            String fraudType) {
        this(eventId, bizNo, occurredAt, payNo, parentOrderNo, txnNo, warningId, fraudType, null);
    }
}
