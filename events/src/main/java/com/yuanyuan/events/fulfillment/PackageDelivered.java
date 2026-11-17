package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 行级签收：交易按行记 signed_at，售后期按行起算。bizNo = packageNo。
 */
public record PackageDelivered(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        String packageNo,
        List<Long> itemIds,
        Instant deliveredAt,
        String bizCode)
        implements DomainEvent {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public PackageDelivered {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A5 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；本模块发事件一律传单据上的业务身份。A7 删除。 */
    public PackageDelivered(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String orderNo,
            long buyerId,
            String deliveryNo,
            String packageNo,
            List<Long> itemIds,
            Instant deliveredAt) {
        this(eventId, bizNo, occurredAt, orderNo, buyerId, deliveryNo, packageNo, itemIds, deliveredAt, "");
    }
}
