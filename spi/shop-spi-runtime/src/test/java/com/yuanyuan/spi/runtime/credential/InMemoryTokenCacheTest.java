package com.yuanyuan.spi.runtime.credential;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.spi.TokenCache;
import com.yuanyuan.spi.TokenCache.Token;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class InMemoryTokenCacheTest {

    /** 可拨的时钟。 */
    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-17T00:00:00Z");

        @Override
        public ZoneOffset getZone() {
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

    private final MutableClock clock = new MutableClock();
    private final InMemoryTokenCache cache = new InMemoryTokenCache(clock, Duration.ofMinutes(5));
    private final AtomicInteger loads = new AtomicInteger();

    private Token load(Duration ttl) {
        int n = loads.incrementAndGet();
        return new Token("t" + n, clock.now.plus(ttl));
    }

    @Test
    void cachesUntilTheRefreshAheadWindowThenReloads() {
        TokenCache tokens = cache.scoped("paypal", "paypal-main");
        assertThat(tokens.get("access-token", () -> load(Duration.ofHours(9)))).isEqualTo("t1");
        clock.now = clock.now.plus(Duration.ofHours(8)).plus(Duration.ofMinutes(54));
        assertThat(tokens.get("access-token", () -> load(Duration.ofHours(9)))).isEqualTo("t1");
        // 剩余不足 5 分钟：提前换新
        clock.now = clock.now.plus(Duration.ofMinutes(2));
        assertThat(tokens.get("access-token", () -> load(Duration.ofHours(9)))).isEqualTo("t2");
        assertThat(loads).hasValue(2);
    }

    @Test
    void shortLivedTokensRefreshAtHalfTheirLifetime() {
        TokenCache tokens = cache.scoped("x", "c");
        assertThat(tokens.get("k", () -> load(Duration.ofMinutes(2)))).isEqualTo("t1");
        clock.now = clock.now.plusSeconds(59);
        assertThat(tokens.get("k", () -> load(Duration.ofMinutes(2)))).isEqualTo("t1");
        clock.now = clock.now.plusSeconds(2);
        assertThat(tokens.get("k", () -> load(Duration.ofMinutes(2)))).isEqualTo("t2");
    }

    @Test
    void keysAreIsolatedPerProviderAndConnectionAndInvalidateDropsOneKey() {
        TokenCache a = cache.scoped("paypal", "main");
        TokenCache b = cache.scoped("paypal", "s1024");
        assertThat(a.get("access-token", () -> load(Duration.ofHours(1)))).isEqualTo("t1");
        assertThat(b.get("access-token", () -> load(Duration.ofHours(1)))).isEqualTo("t2");
        a.invalidate("access-token");
        assertThat(a.get("access-token", () -> load(Duration.ofHours(1)))).isEqualTo("t3");
        assertThat(b.get("access-token", () -> load(Duration.ofHours(1)))).isEqualTo("t2");
        assertThat(a.toString()).doesNotContain("t3");
    }

    @Test
    void keepsTheOldTokenWhenRefreshFailsBeforeExpiryButNotAfter() {
        TokenCache tokens = cache.scoped("x", "c");
        tokens.get("k", () -> load(Duration.ofHours(1)));
        clock.now = clock.now.plus(Duration.ofMinutes(57));
        assertThat(tokens.get("k", () -> {
                    throw new IllegalStateException("token endpoint down");
                }))
                .isEqualTo("t1");
        clock.now = clock.now.plus(Duration.ofMinutes(4));
        assertThatThrownBy(() -> tokens.get("k", () -> {
                    throw new IllegalStateException("token endpoint down");
                }))
                .hasMessage("token endpoint down");
    }

    @Test
    void concurrentCallersShareOneLoad() throws Exception {
        TokenCache tokens = cache.scoped("x", "c");
        CountDownLatch start = new CountDownLatch(1);
        List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 16; i++) {
                pool.submit(() -> {
                    start.await();
                    seen.add(tokens.get("k", () -> {
                        try {
                            Thread.sleep(20);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return load(Duration.ofHours(1));
                    }));
                    return null;
                });
            }
            start.countDown();
        }
        assertThat(seen).hasSize(16).containsOnly("t1");
        assertThat(loads).hasValue(1);
    }
}
