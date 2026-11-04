package com.yuanyuan.events.fulfillment;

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
        LocalDate validTo)
        implements DomainEvent {}
