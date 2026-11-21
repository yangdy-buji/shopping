package com.yuanyuan.events.trade;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 订单价格调整类退款成功（一期只有改地址差额）：结算据此记账。bizNo = orderNo。
 *
 * @param adjustType ADDRESS_CHANGE
 */
public record OrderAdjustmentRefunded(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String parentOrderNo,
        long sellerId,
        String adjustType,
        String adjustNo,
        String refundNo,
        List<AdjustmentSplit> splits,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份为该子单的 biz_code（平台 SPI A9，platform-spi #71）；紧凑构造器把 null（A9 之前登记的旧事件）归一为空串。 */
    public OrderAdjustmentRefunded {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
