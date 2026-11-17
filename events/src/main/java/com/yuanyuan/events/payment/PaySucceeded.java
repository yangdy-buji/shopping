package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 支付成功（payment-events）：支付单只发一次；续费父单与保证金充值同样发此事件，消费方按 bizType 区分。
 * 订阅：交易（校验金额与币种 → 待支付 → 待发货、库存 deduct、税务 commit、发 OrderPaid）、结算（二期保证金充值）。bizNo = parentOrderNo。
 *
 * @param bizType NORMAL / RENEWAL / SELLER_DEPOSIT
 * @param payerType BUYER / SELLER
 * @param method PaymentMethodType 名称；用字符串避免事件库依赖支付模块
 * @param cardBrand 品牌与尾号不属于完整卡信息，用于订单详情与收据的支付方式摘要
 * @param bizCode 支付单的业务身份（父单身份：各子单身份的最近公共祖先，平台 SPI A4，platform-spi #20）；与订单无关或旧事件为空串
 */
public record PaySucceeded(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String payNo,
        String parentOrderNo,
        String bizType,
        String payerType,
        String txnNo,
        Money amount,
        String provider,
        String method,
        String channelChargeId,
        String cardBrand,
        String cardLast4,
        Long savedMethodId,
        Instant paidAt,
        String bizCode)
        implements DomainEvent {
    /** 缺失的 bizCode（平台 SPI A4 之前登记的事件反序列化得到 null）归一为空串。 */
    public PaySucceeded {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** 平台 SPI A4 之前的签名（bizCode 空串，A7 删除）。 */
    public PaySucceeded(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String payNo,
            String parentOrderNo,
            String bizType,
            String payerType,
            String txnNo,
            Money amount,
            String provider,
            String method,
            String channelChargeId,
            String cardBrand,
            String cardLast4,
            Long savedMethodId,
            Instant paidAt) {
        this(
                eventId,
                bizNo,
                occurredAt,
                payNo,
                parentOrderNo,
                bizType,
                payerType,
                txnNo,
                amount,
                provider,
                method,
                channelChargeId,
                cardBrand,
                cardLast4,
                savedMethodId,
                paidAt,
                "");
    }
}
