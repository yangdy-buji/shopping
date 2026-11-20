package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 按行拦截结果（interceptDelivery 同步确定后立即发出；3PL 等 WMS 回执后发出）。订阅：aftersale（成功行进入退款，失败行移出售后单）。bizNo = aftersaleNo。
 */
public record InterceptResult(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String aftersaleNo,
        List<InterceptLineOutcome> lines,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份缺失（A8 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI A8，platform-spi #68）。 */
    public InterceptResult {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
