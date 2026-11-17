package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 支付停在待买家验证（3DS requires_action 超过兜底查询阈值，买家大概率离开了结算页），支付单仍待支付（变更 iteration-5 #323）。不是失败，不计风控失败次数。
 * 订阅：notification（PAYMENT_ACTION_REQUIRED，同一父单一封）。bizNo = parentOrderNo。
 *
 * @param bizCode 支付单的业务身份（父单身份：各子单身份的最近公共祖先，平台 SPI A4，platform-spi #20）；与订单无关或旧事件为空串
 */
public record PaymentActionRequired(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String payNo,
        String parentOrderNo,
        String txnNo,
        long userId,
        String bizCode)
        implements DomainEvent {
    /** 缺失的 bizCode（平台 SPI A4 之前登记的事件反序列化得到 null）归一为空串。 */
    public PaymentActionRequired {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** 平台 SPI A4 之前的签名（bizCode 空串，A7 删除）。 */
    public PaymentActionRequired(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String payNo,
            String parentOrderNo,
            String txnNo,
            long userId) {
        this(eventId, bizNo, occurredAt, payNo, parentOrderNo, txnNo, userId, "");
    }
}
