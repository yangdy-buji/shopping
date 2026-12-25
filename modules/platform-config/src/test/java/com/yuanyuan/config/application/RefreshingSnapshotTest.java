package com.yuanyuan.config.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class RefreshingSnapshotTest {

    private static final Duration TTL = Duration.ofSeconds(30);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-25T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void invalidationDuringLoadIsNotLost() {
        AtomicReference<String> db = new AtomicReference<>("old");
        AtomicReference<RefreshingSnapshot<String>> self = new AtomicReference<>();
        AtomicInteger loads = new AtomicInteger();
        // 第一次加载已读到旧值、还没写回时，别处改库并失效
        RefreshingSnapshot<String> snapshot = new RefreshingSnapshot<>(
                () -> {
                    String read = db.get();
                    if (loads.incrementAndGet() == 1) {
                        db.set("new");
                        self.get().invalidate();
                    }
                    return read;
                },
                TTL,
                clock,
                "initial");
        self.set(snapshot);

        snapshot.get();

        assertThat(snapshot.get()).isEqualTo("new");
        assertThat(snapshot.get()).isEqualTo("new");
        assertThat(loads).hasValue(2);
    }

    @Test
    void failedLoadKeepsThePreviousValueUntilTtlOrInvalidation() {
        AtomicInteger loads = new AtomicInteger();
        RefreshingSnapshot<String> snapshot = new RefreshingSnapshot<>(
                () -> {
                    if (loads.incrementAndGet() == 1) {
                        throw new IllegalStateException("db down");
                    }
                    return "loaded";
                },
                TTL,
                clock,
                "initial");

        assertThat(snapshot.get()).isEqualTo("initial");
        assertThat(snapshot.get()).isEqualTo("initial");
        assertThat(loads).hasValue(1);
        snapshot.invalidate();
        assertThat(snapshot.get()).isEqualTo("loaded");
    }
}
