package com.yuanyuan.common.resilience;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class ChannelCircuitBreakerTest {

    static class Down extends RuntimeException {}

    static class Rejected extends RuntimeException {}

    static class BusinessResult extends RuntimeException {}

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    ChannelCircuitBreaker breaker(boolean enabled, Duration openWait) {
        return new ChannelCircuitBreaker(
                "demo",
                new ChannelCircuitBreaker.Settings(enabled, Duration.ofMinutes(1), 50f, 4, openWait, 2),
                e -> e instanceof Down,
                Rejected::new,
                meters);
    }

    void fail(ChannelCircuitBreaker b) {
        assertThatThrownBy(() -> b.call(() -> {
                    throw new Down();
                }))
                .isInstanceOf(Down.class);
    }

    static void awaitHalfOpen(ChannelCircuitBreaker b) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (b.stateCode() != 1 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(b.stateCode()).isEqualTo(1);
    }

    @Test
    void opensAndRejectsWithoutCallingAndCounts() {
        ChannelCircuitBreaker b = breaker(true, Duration.ofMinutes(5));
        assertThat(meters.get("shop.channel.breaker.rejected").counter().count())
                .isZero();
        for (int i = 0; i < 4; i++) {
            fail(b);
        }
        assertThat(b.state()).isEqualTo("OPEN");
        assertThat(b.accepting()).isFalse();
        assertThat(meters.get("shop.channel.breaker.state")
                        .tag("channel", "demo")
                        .gauge()
                        .value())
                .isEqualTo(2d);
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> b.call(calls::incrementAndGet)).isInstanceOf(Rejected.class);
        assertThatThrownBy(() -> b.run(calls::incrementAndGet)).isInstanceOf(Rejected.class);
        assertThat(calls).hasValue(0);
        assertThat(meters.get("shop.channel.breaker.rejected").counter().count())
                .isEqualTo(2d);
    }

    @Test
    void businessResultsAreNotAnOutage() {
        ChannelCircuitBreaker b = breaker(true, Duration.ofMinutes(5));
        for (int i = 0; i < 8; i++) {
            assertThatThrownBy(() -> b.call(() -> {
                        throw new BusinessResult();
                    }))
                    .isInstanceOf(BusinessResult.class);
        }
        assertThat(b.state()).isEqualTo("CLOSED");
    }

    @Test
    void movesToHalfOpenWithoutTrafficThenClosesOnSuccess() throws Exception {
        ChannelCircuitBreaker b = breaker(true, Duration.ofMillis(50));
        for (int i = 0; i < 4; i++) {
            fail(b);
        }
        assertThat(b.state()).isEqualTo("OPEN");
        // 没有任何流量也转半开：告警（state == 2）能恢复
        awaitHalfOpen(b);
        assertThat(b.accepting()).isTrue();
        assertThat(b.<Integer>call(() -> 1)).isEqualTo(1);
        assertThat(b.<Integer>call(() -> 1)).isEqualTo(1);
        assertThat(b.state()).isEqualTo("CLOSED");
    }

    @Test
    void failedProbeReopens() throws Exception {
        ChannelCircuitBreaker b = breaker(true, Duration.ofSeconds(1));
        for (int i = 0; i < 4; i++) {
            fail(b);
        }
        awaitHalfOpen(b);
        fail(b);
        fail(b);
        assertThat(b.state()).isEqualTo("OPEN");
    }

    @Test
    void disabledNeverOpens() {
        ChannelCircuitBreaker b = breaker(false, Duration.ofMinutes(5));
        for (int i = 0; i < 8; i++) {
            fail(b);
        }
        assertThat(b.accepting()).isTrue();
        assertThat(b.<Integer>call(() -> 7)).isEqualTo(7);
        assertThat(b.channel()).isEqualTo("demo");
    }

    @Test
    void settingsFallBackFromChannelToCommonToDefault() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("shop.channel.breaker.minimum-calls", "20")
                .withProperty("shop.channel.breaker.stripe.open-wait", "PT5S");
        ChannelCircuitBreaker.Settings s = ChannelCircuitBreaker.Settings.from(env, "stripe");
        assertThat(s.minimumCalls()).isEqualTo(20);
        assertThat(s.openWait()).isEqualTo(Duration.ofSeconds(5));
        assertThat(s.window()).isEqualTo(Duration.ofMinutes(1));
        assertThat(s.enabled()).isTrue();
        assertThat(ChannelCircuitBreaker.Settings.from(env, "paypal").openWait())
                .isEqualTo(Duration.ofSeconds(30));
    }
}
