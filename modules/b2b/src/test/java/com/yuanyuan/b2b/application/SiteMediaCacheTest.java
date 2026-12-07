package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.b2b.domain.SiteImages;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SiteMediaCacheTest {

    Instant now = Instant.parse("2026-11-24T00:00:00Z");
    final AtomicInteger reads = new AtomicInteger();
    volatile String sha = "a";

    final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };

    final SiteMediaCache cache = new SiteMediaCache(clock, Duration.ofMinutes(30));

    /** 上传签名有效期内还能被覆盖写：隔够时间再看一次没变，才不再读。 */
    @Test
    void trustsOnlyAfterASecondLookPastTheUploadWindow() {
        assertThat(read()).isEqualTo("a");
        now = now.plus(Duration.ofMinutes(9));
        sha = "b";
        assertThat(read()).as("窗口内被覆盖").isEqualTo("b");
        now = now.plus(Duration.ofMinutes(29));
        read();
        assertThat(reads).hasValue(3);
        now = now.plus(Duration.ofMinutes(2));
        read();
        assertThat(reads).hasValue(4);
        read();
        assertThat(reads).as("已确认不变").hasValue(4);
        cache.forget("k");
        read();
        assertThat(reads).hasValue(5);
    }

    @Test
    void failuresAreNotCachedAndSizeIsBounded() {
        assertThatThrownBy(() -> cache.get("bad", k -> {
                    throw new IllegalStateException();
                }))
                .isInstanceOf(IllegalStateException.class);
        int max = 50;
        SiteMediaCache zero = new SiteMediaCache(clock, Duration.ZERO, max);
        for (int round = 0; round < 2; round++) {
            for (int i = 0; i <= max; i++) {
                zero.get("k" + i, k -> item(k));
            }
        }
        // 超过上限的最早用过的被挤掉，仍能重新读
        zero.get("k0", k -> {
            reads.incrementAndGet();
            return item(k);
        });
        assertThat(reads).hasValue(1);
    }

    private String read() {
        return cache.get("k", k -> {
                    reads.incrementAndGet();
                    return item(sha);
                })
                .sha256();
    }

    private static SiteMediaCache.Item item(String sha) {
        return new SiteMediaCache.Item(sha, "media/" + sha + ".png", new SiteImages.Type("png", "image/png"));
    }
}
