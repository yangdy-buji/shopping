package com.yuanyuan.events.channel.payment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 标准化渠道支付事件（事件目录 channel（支付）；支付“webhook 处理”）。channel-payment 验签、写收件箱后在同一事务内发布；
 * payment 是唯一消费方，按 (provider, channelEventId) 写 channel_event 去重后推进支付尝试。bizNo = channelPaymentId（退款类为 channelRefundId，拒付类为 channelDisputeId）。
 *
 * <p>不带原始负载（可能含账单地址、邮箱），排障看渠道模块的 payment_webhook_inbox（inboxId）。
 *
 * @param channelEventId 渠道事件 ID（Stripe evt_…）
 * @param type StandardEventType 名称；用字符串避免事件库依赖渠道模块
 * @param failReason FailReason 名称，可空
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
        long inboxId)
        implements DomainEvent {}
