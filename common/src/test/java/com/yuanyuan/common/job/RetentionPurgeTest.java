package com.yuanyuan.common.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.config.SysConfig;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 只增不删的技术表分批删除（变更 iteration-5 #842）：参数下限与范围、截止时间、按批循环与时间预算。 */
class RetentionPurgeTest {

    static SysConfig config(Map<String, String> values) {
        return key -> Optional.ofNullable(values.get(key));
    }

    @Test
    void retentionDaysUseTheDefaultAndNeverGoBelowTheFloor() {
        assertThat(RetentionPurge.retentionDays(config(Map.of()), "k", 30)).isEqualTo(30);
        assertThat(RetentionPurge.retentionDays(config(Map.of("k", "45")), "k", 30))
                .isEqualTo(45);
        assertThat(RetentionPurge.retentionDays(config(Map.of("k", "1")), "k", 30))
                .isEqualTo(RetentionPurge.MIN_RETENTION_DAYS);
        assertThat(RetentionPurge.retentionDays(config(Map.of("k", "abc")), "k", 30))
                .isEqualTo(30);
    }

    @Test
    void batchSizeIsClampedAndFallsBackOnBadValues() {
        assertThat(RetentionPurge.batchSize(config(Map.of()), "b", 5000)).isEqualTo(5000);
        assertThat(RetentionPurge.batchSize(config(Map.of("b", "1")), "b", 5000))
                .isEqualTo(RetentionPurge.MIN_BATCH);
        assertThat(RetentionPurge.batchSize(config(Map.of("b", "999999")), "b", 5000))
                .isEqualTo(RetentionPurge.MAX_BATCH);
        assertThat(RetentionPurge.batchSize(config(Map.of("b", "x")), "b", 5000))
                .isEqualTo(5000);
    }

    @Test
    void cutoffIsUtcNowMinusTheRetention() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-08T03:00:00Z"), ZoneId.of("America/Los_Angeles"));
        assertThat(RetentionPurge.cutoff(clock, 30)).isEqualTo(LocalDateTime.of(2026, 11, 8, 3, 0));
    }

    @Test
    void deletesInBatchesUntilAShortBatch() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-08T03:00:00Z"), ZoneOffset.UTC);
        List<Integer> sizes = new ArrayList<>(List.of(100, 100, 40));
        List<Integer> asked = new ArrayList<>();
        long total = RetentionPurge.run(clock, Duration.ofMinutes(1), LocalDateTime.MIN, 100, (cutoff, batch) -> {
            asked.add(batch);
            return sizes.removeFirst();
        });
        assertThat(total).isEqualTo(240);
        assertThat(asked).containsExactly(100, 100, 100);
    }

    @Test
    void stopsWhenTheTimeBudgetIsUsed() {
        Instant[] now = {Instant.parse("2026-12-08T03:00:00Z")};
        Clock clock = new Clock() {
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
                return now[0];
            }
        };
        long total = RetentionPurge.run(clock, Duration.ofMinutes(25), LocalDateTime.MIN, 100, (cutoff, batch) -> {
            now[0] = now[0].plus(Duration.ofMinutes(10));
            return batch;
        });
        assertThat(total).isEqualTo(300);
    }
}
