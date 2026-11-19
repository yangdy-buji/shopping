package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.domain.FunnelEvents;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository;
import com.yuanyuan.analytics.infrastructure.EventOutboxRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 履约时长（order_shipped / order_delivered 的 hours_since_paid）：支付时间先取发件箱里该子单 order_paid 的发生时间（保留 7 天），没有时取订单归因快照的
 * paid_at（归因开关打开时才有）；都没有时不带该属性。小时数保留 1 位小数。
 */
@Component
class FunnelTiming {

    private final EventOutboxRepository outbox;
    private final AnalyticsReportRepository reports;

    FunnelTiming(EventOutboxRepository outbox, AnalyticsReportRepository reports) {
        this.outbox = outbox;
        this.reports = reports;
    }

    Optional<BigDecimal> hoursSincePaid(String orderNo, Instant at) {
        if (orderNo == null || at == null) {
            return Optional.empty();
        }
        LocalDateTime paid = outbox.occurredAtOf(orderNo, FunnelEvents.ORDER_PAID)
                .or(() -> Optional.ofNullable(reports.paidAtOf(orderNo)))
                .orElse(null);
        if (paid == null) {
            return Optional.empty();
        }
        long seconds = Duration.between(paid.toInstant(ZoneOffset.UTC), at).getSeconds();
        if (seconds < 0) {
            return Optional.empty();
        }
        return Optional.of(BigDecimal.valueOf(seconds).divide(BigDecimal.valueOf(3600), 1, RoundingMode.HALF_UP));
    }
}
