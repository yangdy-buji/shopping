package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 退款失败（payment-events）。订阅：售后、通知（运营待办 REFUND_FAILED）。bizNo = 业务单号。
 *
 * @param refundBizType RefundBizType 名称
 * @param permanent 卡已注销、账户关闭等永久失败，转线下退款
 */
public record RefundFailed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String refundNo,
        String refundBizType,
        String payNo,
        String parentOrderNo,
        Money amount,
        String failCode,
        boolean permanent)
        implements DomainEvent {}
