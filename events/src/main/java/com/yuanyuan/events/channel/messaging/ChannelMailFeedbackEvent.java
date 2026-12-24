package com.yuanyuan.events.channel.messaging;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 邮件供应商的退信与投诉回调（消息契约 1.1 回调端口）：channel-messaging 验签、解析后同事务发布，每个收件地址一条；notification 是唯一消费方
 * （写抑制名单，范围 ALL）。不带明文地址，只带邮箱哈希（{@code Hashes.emailHash}，与发送日志、抑制名单同一算法）。bizNo = provider:回调 id。
 *
 * @param provider 提供方 code（resend / ses）
 * @param channelEventId 供应商侧的回调 id（重投时不变）
 * @param feedbackType HARD_BOUNCE / COMPLAINT
 * @param addressHash 收件地址的哈希
 * @param providerMessageId 供应商侧的消息 id，可为空串
 */
public record ChannelMailFeedbackEvent(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String provider,
        String channelEventId,
        String feedbackType,
        String addressHash,
        String providerMessageId,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 渠道层不识别业务身份，恒为空串（发布方传 {@link BizCoded#NONE}）。 */
    public ChannelMailFeedbackEvent {
        bizCode = bizCode == null ? "" : bizCode;
        providerMessageId = providerMessageId == null ? "" : providerMessageId;
    }
}
