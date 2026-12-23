package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.payment.infrastructure.ReconcileMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 渠道对账差异指标（变更 platform-spi #941）：按渠道报未处理条数，1 分钟内复用，查询失败为 -1。 */
class ReconcileMetricsTest {

    static final Instant T0 = Instant.parse("2026-12-23T04:00:00Z");

    final ReconcileMapper rec = mock(ReconcileMapper.class);
    final Clock clock = mock(Clock.class);
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    double gauge(String provider) {
        return registry.get(ReconcileMetrics.OPEN_DIFFS)
                .tag("provider", provider)
                .gauge()
                .value();
    }

    @Test
    void reportsOpenDiffsPerProviderAndFallsBackAfterResolution() {
        when(clock.instant()).thenReturn(T0);
        when(rec.countDiffs("stripe", null, "OPEN")).thenReturn(126L);
        ReconcileMetrics metrics = new ReconcileMetrics(rec, clock, registry);
        assertThat(gauge("stripe")).isEqualTo(126);
        assertThat(gauge("paypal")).isZero();

        when(rec.countDiffs("stripe", null, "OPEN")).thenReturn(0L);
        assertThat(gauge("stripe")).isEqualTo(126);
        when(clock.instant()).thenReturn(T0.plus(ReconcileMetrics.CACHE));
        assertThat(gauge("stripe")).isZero();
        assertThat(metrics.open("stripe")).isZero();
    }

    @Test
    void queryFailureReportsMinusOneForThatProviderOnly() {
        when(clock.instant()).thenReturn(T0);
        when(rec.countDiffs("stripe", null, "OPEN")).thenThrow(new IllegalStateException("db down"));
        when(rec.countDiffs("paypal", null, "OPEN")).thenReturn(2L);
        ReconcileMetrics metrics = new ReconcileMetrics(rec, clock, registry);
        assertThat(metrics.open("stripe")).isEqualTo(-1);
        assertThat(gauge("paypal")).isEqualTo(2);
    }
}
