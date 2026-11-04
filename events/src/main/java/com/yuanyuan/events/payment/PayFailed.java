package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 某次支付尝试失败（payment-events）；支付单仍是 WAIT_PAY，可重新支付。订阅：用户（风控付款失败计数）、通知（AUTH_REQUIRED 时验证链接）、
 * 交易（二期续费催缴；bizType = NORMAL 二期映射为业务事件 OrderPaymentFailed）。bizNo = parentOrderNo。
 *
 * @param failReason FailReason 名称
 * @param userId 付款方（通知 PAYMENT_ACTION_REQUIRED 用，变更 iteration-5 #323；发布登记里的旧事件为 0，不发通知）
 */
public record PayFailed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String payNo,
        String parentOrderNo,
        String bizType,
        String txnNo,
        String failReason,
        boolean offSession,
        int attemptNo,
        long userId)
        implements DomainEvent {}
