package com.yuanyuan.events.channel.logistics;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 标准化物流轨迹事件（事件目录 channel（物流）；系统交互 §2 入站流水线）。channel-logistics 验签、写 logistics_webhook_inbox 后在同一事务内发布；
 * fulfillment 是唯一消费方，按 eventId 去重、按包裹状态机只向前推进（乱序的旧状态忽略）。bizNo = trackingNo。
 * 不带原始负载（排障看收件箱 inboxId，变更 iteration-3 #13）。
 *
 * @param channelEventId 渠道事件 ID（收件箱去重键）
 * @param providerShipmentId 非本平台购买的运单（买家自寄、商家配送）为空
 * @param points 按 eventTime 升序
 */
public record ChannelTrackingEvent(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String provider,
        String channelEventId,
        String providerShipmentId,
        String carrierCode,
        String trackingNo,
        List<TrackingPoint> points,
        long inboxId,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 渠道层不识别业务身份（渠道适配只做外部报文归一，不查单据），业务身份恒为空串，消费方按渠道单号关联到本模块单据后用单据上的身份（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public ChannelTrackingEvent {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
