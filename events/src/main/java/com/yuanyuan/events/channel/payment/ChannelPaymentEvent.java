package com.yuanyuan.events.channel.payment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 标准化渠道支付事件（事件目录 channel（支付）；支付“webhook 处理”）。channel-payment 验签、写收件箱后在同一事务内发布；
 * payment 是唯一消费方，按 (provider, channelEventId) 写 channel_event 去重后推进支付尝试。bizNo = channelPaymentId（退款类为 channelRefundId，拒付类为 channelDisputeId）。
 *
 * <p>不带原始负载（可能含账单地址、邮箱），排障看渠道模块的 payment_webhook_inbox（inboxId）。
 *
 * @param channelEventId 渠道事件 ID（Stripe evt_…）
 * @param type StandardEventType 名称；用字符串避免事件库依赖渠道模块
 * @param failReason FailReason 名称，可空
 * @param disputeStatus 渠道拒付状态原文（Stripe warning_needs_response / needs_response / under_review / won / lost / warning_closed …），迭代 4 追加
 * @param disputeReason 渠道拒付原因（fraudulent / product_not_received …），迭代 4 追加
 * @param evidenceDueBy 举证截止，迭代 4 追加
 * @param warningId 早期欺诈预警号（Stripe issfr_…），迭代 4 追加
 * @param fraudType 早期欺诈预警类型，迭代 4 追加
 * @param disputeFunds 拒付相关的渠道余额交易（扣款、返还及其费用），迭代 4 追加；payment 按余额交易号记 DISPUTE / DISPUTE_REVERSAL / FEE 流水
 */
public record ChannelPaymentEvent(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String provider,
        String channelEventId,
        String type,
        String rawType,
        String channelPaymentId,
        String channelChargeId,
        String channelRefundId,
        String channelDisputeId,
        String balanceTxnId,
        Money amount,
        Money fee,
        String channelFailCode,
        String failReason,
        long inboxId,
        String disputeStatus,
        String disputeReason,
        Instant evidenceDueBy,
        String warningId,
        String fraudType,
        List<DisputeFunds> disputeFunds)
        implements DomainEvent {

    /** 迭代 2 的构造器（无拒付字段），保持源码兼容。 */
    public ChannelPaymentEvent(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String provider,
            String channelEventId,
            String type,
            String rawType,
            String channelPaymentId,
            String channelChargeId,
            String channelRefundId,
            String channelDisputeId,
            String balanceTxnId,
            Money amount,
            Money fee,
            String channelFailCode,
            String failReason,
            long inboxId) {
        this(
                eventId,
                bizNo,
                occurredAt,
                provider,
                channelEventId,
                type,
                rawType,
                channelPaymentId,
                channelChargeId,
                channelRefundId,
                channelDisputeId,
                balanceTxnId,
                amount,
                fee,
                channelFailCode,
                failReason,
                inboxId,
                null,
                null,
                null,
                null,
                null,
                List.of());
    }

    /**
     * 拒付的一笔渠道余额交易。
     *
     * @param balanceTxnId 渠道余额交易号（Stripe txn_…）
     * @param amount 带符号：负 = 从平台余额扣走（拒付扣款），正 = 返还（胜诉）
     * @param fee 带符号的费用：正 = 平台付出的拒付费，负 = 退回的费用
     */
    public record DisputeFunds(String balanceTxnId, Money amount, Money fee) {}
}
