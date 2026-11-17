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
 * @param bizCode 支付单的业务身份（父单身份：各子单身份的最近公共祖先，平台 SPI A4，platform-spi #20）；与订单无关或旧事件为空串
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
        Instant finishedAt,
        String bizCode)
        implements DomainEvent {
    /** 缺失的 bizCode（平台 SPI A4 之前登记的事件反序列化得到 null）归一为空串。 */
    public RefundSucceeded {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** 平台 SPI A4 之前的签名（bizCode 空串，A7 删除）。 */
    public RefundSucceeded(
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
            Instant finishedAt) {
        this(
                eventId,
                bizNo,
                occurredAt,
                refundNo,
                refundBizType,
                payNo,
                parentOrderNo,
                txnNo,
                amount,
                method,
                finishedAt,
                "");
    }
}
