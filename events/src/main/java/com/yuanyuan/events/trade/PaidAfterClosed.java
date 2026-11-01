package com.yuanyuan.events.trade;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 关单后到账（trade-events）：交易收到 PaySucceeded 时父单已关闭。订阅：payment（按 txnNo 全额退款，biz_type = PAID_AFTER_CLOSED）、
 * notification（买家说明邮件与运营待办）。bizNo = parentOrderNo。
 */
public record PaidAfterClosed(
        String eventId, String bizNo, Instant occurredAt, long userId, String payNo, String txnNo, Money paidAmount)
        implements DomainEvent {}
