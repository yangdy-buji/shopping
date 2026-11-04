package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 支付停在待买家验证（3DS requires_action 超过兜底查询阈值，买家大概率离开了结算页），支付单仍待支付（变更 iteration-5 #323）。不是失败，不计风控失败次数。
 * 订阅：notification（PAYMENT_ACTION_REQUIRED，同一父单一封）。bizNo = parentOrderNo。
 */
public record PaymentActionRequired(
        String eventId, String bizNo, Instant occurredAt, String payNo, String parentOrderNo, String txnNo, long userId)
        implements DomainEvent {}
