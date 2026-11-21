package com.yuanyuan.events.channel.logistics;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 承运商复核重量或尺寸后的补收（EasyPost shipment.invoice.updated）；履约记入 package.cost_adjustment 并发 ShippingLabelCharged（ADJUSTMENT）。bizNo = providerShipmentId。
 *
 * @param adjustment 补收为正、退回为负
 */
public record ChannelCostAdjustedEvent(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String provider,
        String channelEventId,
        String providerShipmentId,
        String trackingNo,
        Money adjustment,
        String reason,
        long inboxId,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 渠道层不识别业务身份（渠道适配只做外部报文归一，不查单据），业务身份恒为空串，消费方按渠道单号关联到本模块单据后用单据上的身份（发布方传 {@link BizCoded#NONE}；平台 SPI A9，platform-spi #73）；紧凑构造器把 null 归一为空串。 */
    public ChannelCostAdjustedEvent {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
