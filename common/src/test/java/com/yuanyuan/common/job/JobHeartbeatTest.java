package com.yuanyuan.common.job;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class JobHeartbeatTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-21T08:00:00Z"), ZoneOffset.UTC);
    private final JobHeartbeat heartbeat = new JobHeartbeat(registry, clock);

    @Test
    void successReportsEpochSeconds() {
        heartbeat.success("demo.job");
        heartbeat.success("demo.job");
        assertThat(registry.get(JobHeartbeat.METRIC)
                        .tag("job", "demo.job")
                        .gauge()
                        .value())
                .isEqualTo(clock.instant().getEpochSecond());
    }

    @Test
    void expectRegistersPeriodAndTrackingStart() {
        heartbeat.expect("demo.job", Duration.ofMinutes(1));
        heartbeat.expect("demo.job", Duration.ofMinutes(10));
        heartbeat.expect("other.job", Duration.ofHours(24));

        assertThat(registry.get(JobHeartbeat.PERIOD_METRIC)
                        .tag("job", "demo.job")
                        .gauge()
                        .value())
                .isEqualTo(600);
        assertThat(registry.get(JobHeartbeat.SINCE_METRIC)
                        .tag("job", "demo.job")
                        .gauge()
                        .value())
                .isEqualTo(clock.instant().getEpochSecond());
        assertThat(heartbeat.expectedJobs()).isEqualTo(2);
    }

    @Test
    void ignoresNonPositivePeriods() {
        heartbeat.expect("a", null);
        heartbeat.expect("b", Duration.ZERO);
        heartbeat.expect("c", Duration.ofSeconds(-1));
        assertThat(heartbeat.expectedJobs()).isZero();
        assertThat(registry.find(JobHeartbeat.PERIOD_METRIC).gauges()).isEmpty();
    }
}
