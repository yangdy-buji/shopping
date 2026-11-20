package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 异常后恢复正常轨迹：交易解除 LOGISTICS_EXCEPTION 暂停。bizNo = packageNo。
 */
public record PackageTrackingRecovered(
        String eventId, String bizNo, Instant occurredAt, String orderNo, String packageNo, String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public PackageTrackingRecovered {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
