package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.time.LocalDate;

/** 服务方或技师资质 30 天内到期（bizNo = 资质 id）：提醒运营。 */
public record ProviderLicenseExpiring(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long providerId,
        Long technicianId,
        String licenseType,
        LocalDate validTo,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 与订单无关，业务身份恒为空串（平台 SPI A8，platform-spi #68）；紧凑构造器把 null 归一为空串。 */
    public ProviderLicenseExpiring {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
