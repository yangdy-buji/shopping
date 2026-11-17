package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 补发已出库：通知买家；二期结算按责任方记补发成本。bizNo = aftersaleNo。
 */
public record AftersaleReshipped(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String orderNo,
        long userId,
        long sellerId,
        String reshipDeliveryNo,
        List<ReshipLineBrief> lines,
        String responsibility,
        String bizCode)
        implements DomainEvent {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public AftersaleReshipped {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A5 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；本模块发事件一律传单据上的业务身份。A7 删除。 */
    public AftersaleReshipped(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String aftersaleNo,
            String orderNo,
            long userId,
            long sellerId,
            String reshipDeliveryNo,
            List<ReshipLineBrief> lines,
            String responsibility) {
        this(
                eventId,
                bizNo,
                occurredAt,
                aftersaleNo,
                orderNo,
                userId,
                sellerId,
                reshipDeliveryNo,
                lines,
                responsibility,
                "");
    }
}
