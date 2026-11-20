package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 轨迹异常（failure / error / cancelled）：交易写 LOGISTICS_EXCEPTION 暂停；转客服；通知买家。bizNo = packageNo。
 */
public record LogisticsException(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        String packageNo,
        String rawCode,
        String description,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public LogisticsException {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
