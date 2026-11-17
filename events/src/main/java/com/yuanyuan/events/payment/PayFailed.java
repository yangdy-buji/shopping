package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 某次支付尝试失败（payment-events）；支付单仍是 WAIT_PAY，可重新支付。订阅：用户（风控付款失败计数）、通知（AUTH_REQUIRED 时验证链接）、
 * 交易（二期续费催缴；bizType = NORMAL 二期映射为业务事件 OrderPaymentFailed）。bizNo = parentOrderNo。
 *
 * @param failReason FailReason 名称
 * @param userId 付款方（通知 PAYMENT_ACTION_REQUIRED 用，变更 iteration-5 #323；发布登记里的旧事件为 0，不发通知）
 * @param bizCode 支付单的业务身份（父单身份：各子单身份的最近公共祖先，平台 SPI A4，platform-spi #20）；与订单无关或旧事件为空串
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
        long userId,
        String bizCode)
        implements DomainEvent {
    /** 缺失的 bizCode（平台 SPI A4 之前登记的事件反序列化得到 null）归一为空串。 */
    public PayFailed {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** 平台 SPI A4 之前的签名（bizCode 空串，A7 删除）。 */
    public PayFailed(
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
            long userId) {
        this(
                eventId,
                bizNo,
                occurredAt,
                payNo,
                parentOrderNo,
                bizType,
                txnNo,
                failReason,
                offSession,
                attemptNo,
                userId,
                "");
    }
}
