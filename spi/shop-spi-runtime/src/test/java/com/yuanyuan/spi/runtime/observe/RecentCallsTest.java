package com.yuanyuan.spi.runtime.observe;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class RecentCallsTest {

    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-17T10:00:00Z");

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    void countsTheLastHourAndTreatsBusinessRejectionsAsNotFailed() {
        MutableClock clock = new MutableClock();
        RecentCalls recent = new RecentCalls(clock);
        recent.record("pkg", "PaymentProvider", "success");
        recent.record("pkg", "PaymentProvider", "business_rejected");
        recent.record("pkg", "PaymentProvider", "timeout");
        assertThat(recent.of("pkg").calls()).isEqualTo(3);
        assertThat(recent.of("pkg").failures()).isEqualTo(1);
        assertThat(recent.of("pkg").failureRate()).isEqualTo(1.0 / 3);
        assertThat(recent.of("pkg").lastFailure().outcome()).isEqualTo("timeout");

        clock.now = clock.now.plus(Duration.ofMinutes(30));
        recent.record("pkg", "PaymentProvider", "success");
        assertThat(recent.of("pkg").calls()).isEqualTo(4);

        // 一小时之后，最早那一分钟的调用滑出窗口；最近一次失败仍保留
        clock.now = clock.now.plus(Duration.ofMinutes(31));
        assertThat(recent.of("pkg").calls()).isEqualTo(1);
        assertThat(recent.of("pkg").failures()).isZero();
        assertThat(recent.of("pkg").lastFailure()).isNotNull();
        assertThat(recent.of("none")).isEqualTo(RecentCalls.Stats.EMPTY);
        assertThat(recent.snapshot()).containsOnlyKeys("pkg");
    }
}
