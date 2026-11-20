package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/** 服务方暂停（资质到期、质量或人工；bizNo = 服务方 id）：停止派单，已派未开工的工单转人工改派。 */
public record ProviderSuspended(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long providerId,
        String reason,
        int affectedWorkOrders,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（平台 SPI A8，platform-spi #68）；紧凑构造器把 null 归一为空串。 */
    public ProviderSuspended {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
