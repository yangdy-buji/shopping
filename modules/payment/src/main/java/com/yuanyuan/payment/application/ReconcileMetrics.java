package com.yuanyuan.payment.application;

import com.yuanyuan.payment.infrastructure.ReconcileMapper;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 渠道日对账差异指标 {@code shop_payment_reconcile_open_diffs{provider}}：还没有人处理的差异（OPEN）条数，告警 shop-payment-reconcile-diff
 * （docs/runbook/alerting.md，变更 platform-spi #940）。跨日待核对（PENDING_NEXT_DAY）与待复核（RESOLVING）不计。
 * 只在 worker 上报；抓取时查询、1 分钟内复用结果，重启后不丢、处置后随即回落；查询失败为 -1。
 */
@Component
@Profile("worker")
class ReconcileMetrics {

    private static final Logger log = LoggerFactory.getLogger(ReconcileMetrics.class);
    static final String OPEN_DIFFS = "shop.payment.reconcile.open_diffs";
    static final Duration CACHE = Duration.ofMinutes(1);

    private final ReconcileMapper rec;
    private final Clock clock;
    private final Map<String, Snapshot> snapshots = new ConcurrentHashMap<>();

    record Snapshot(long count, Instant takenAt) {}

    ReconcileMetrics(ReconcileMapper rec, Clock clock, MeterRegistry registry) {
        this.rec = rec;
        this.clock = clock;
        for (String provider : new TreeSet<>(ReconcileService.PROVIDERS)) {
            Gauge.builder(OPEN_DIFFS, this, m -> m.open(provider))
                    .description("Open channel reconciliation differences")
                    .tag("provider", provider)
                    .register(registry);
        }
    }

    long open(String provider) {
        Instant now = clock.instant();
        Snapshot s = snapshots.get(provider);
        if (s != null && Duration.between(s.takenAt(), now).compareTo(CACHE) < 0) {
            return s.count();
        }
        long count;
        try {
            count = rec.countDiffs(provider, null, "OPEN");
        } catch (RuntimeException e) {
            log.warn(
                    "reconcile diff metric unavailable for {}: {}",
                    provider,
                    e.getClass().getSimpleName());
            count = -1;
        }
        snapshots.put(provider, new Snapshot(count, now));
        return count;
    }
}
