package com.yuanyuan.events.channel.logistics;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 面单作废（退费）的异步结果；履约更新 package.void_status，REFUNDED 发 ShippingLabelCharged（VOID_REFUND），REJECTED 告警核查包裹去向。bizNo = providerShipmentId。
 *
 * @param voidStatus VoidStatus 名称：SUBMITTED / REFUNDED / REJECTED
 */
public record ChannelVoidResultEvent(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String provider,
        String channelEventId,
        String providerShipmentId,
        String voidStatus,
        String message,
        long inboxId,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 渠道层不识别业务身份（渠道适配只做外部报文归一，不查单据），业务身份恒为空串，消费方按渠道单号关联到本模块单据后用单据上的身份（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public ChannelVoidResultEvent {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
