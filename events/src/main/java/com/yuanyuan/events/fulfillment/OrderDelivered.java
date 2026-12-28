package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 子单全部发货单签收：交易 auto_complete_at = min(当前值, 签收 + N 天)；settlement 在收入确认切换为签收时点时据此转收入（用户决定 #2）；notification 发签收邮件。bizNo = orderNo。
 *
 * @param shipMode PICKUP 表示门店自提、买家已取货（cn-#144）；其余与旧事件为 null
 */
public record OrderDelivered(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String parentOrderNo,
        long buyerId,
        long sellerId,
        Instant deliveredAt,
        String bizCode,
        String shipMode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public OrderDelivered {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
