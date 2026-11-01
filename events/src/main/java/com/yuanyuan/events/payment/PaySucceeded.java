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
        Instant paidAt)
        implements DomainEvent {}
