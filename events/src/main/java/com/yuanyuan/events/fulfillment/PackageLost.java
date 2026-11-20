package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 判定丢件（出库后超过承诺送达上限 + N 天且 N 天无新轨迹）：交易写 PACKAGE_LOST 暂停；售后建系统售后单（买家选退款或补发）。bizNo = packageNo。
 */
public record PackageLost(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        String packageNo,
        List<LineQuantity> lines,
        Instant lastTrackAt,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public PackageLost {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
