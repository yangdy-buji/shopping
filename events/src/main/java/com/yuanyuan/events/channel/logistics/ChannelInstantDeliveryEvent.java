package com.yuanyuan.events.channel.logistics;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 即时配送服务商推送的配送单变化（中国站，cn-#170）。不带骑手姓名、电话与位置（个人信息），要展示时向渠道查单。推送可能乱序，状态也可能倒退
 * （骑手取消后重新派单），消费方按 {@code statusAt} 判断先后。bizNo = deliveryNo，服务商没带时为 providerOrderNo。
 *
 * @param deliveryNo 平台配送单号，服务商没带为空
 * @param status PENDING / ACCEPTED / ARRIVED / DELIVERING / DELIVERED / RETURNED / CANCELLED / FAILED；只推送费用时为空
 * @param courier 接单运力的标准码，没有为空
 * @param cost 实际运费，没有为空
 * @param penalty 取消违约金，没有为空
 * @param reason 取消或失败的原因码（NO_COURIER、OTHER……），其他状态为空
 * @param statusAt 服务商记录的发生时间
 */
public record ChannelInstantDeliveryEvent(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String provider,
        String channelEventId,
        String providerOrderNo,
        String deliveryNo,
        String status,
        String courier,
        Money cost,
        Money penalty,
        String reason,
        Instant statusAt,
        long inboxId,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 渠道层不识别业务身份，恒为空串，消费方按配送单关联到本模块单据后用单据上的身份（同 {@link ChannelVoidResultEvent}）。 */
    public ChannelInstantDeliveryEvent {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
