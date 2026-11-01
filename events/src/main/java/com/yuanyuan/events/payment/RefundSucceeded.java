package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 退款成功（payment-events，含线下退款登记完成）。订阅：售后、交易（PAID_AFTER_CLOSED 整单记退款账本，ADDRESS_CHANGE 记差额）、通知。
 * bizNo = 业务单号（售后单号 / 交易流水号 / 改地址变更单号）。
 *
 * @param refundBizType RefundBizType 名称（设计字段名 bizType 与 DomainEvent.bizNo 易混，改名 refundBizType，变更 #21）
 * @param method ONLINE / OFFLINE
 */
public record RefundSucceeded(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String refundNo,
        String refundBizType,
        String payNo,
        String parentOrderNo,
        String txnNo,
        Money amount,
        String method,
        Instant finishedAt)
        implements DomainEvent {}
