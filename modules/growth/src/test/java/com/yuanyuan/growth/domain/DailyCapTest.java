package com.yuanyuan.growth.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

/** 每日上限、业务日窗口、顺延与退避（平台 SPI 计划 G3 步骤 4、5）。 */
class DailyCapTest {

    @Test
    void capIsTheSmallerOfAccountCapAndHalfThePlatformQuota() {
        assertThat(PublishPolicy.dailyCap(3, 50)).isEqualTo(3);
        assertThat(PublishPolicy.dailyCap(10, 7)).isEqualTo(7);
        assertThat(PublishPolicy.dailyCap(2, Integer.MAX_VALUE)).isEqualTo(2);
        assertThat(PublishPolicy.dailyCap(0, 7)).isZero();
    }

    @Test
    void businessDayIsLosAngelesMidnightToMidnight() {
        // 2026-11-20 07:30 UTC = 2026-11-19 23:30 PST
        Instant[] d = PublishPolicy.businessDay(Instant.parse("2026-11-20T07:30:00Z"));
        assertThat(d[0]).isEqualTo(Instant.parse("2026-11-19T08:00:00Z"));
        assertThat(d[1]).isEqualTo(Instant.parse("2026-11-20T08:00:00Z"));
    }

    @Test
    void deferredTaskMovesToTheSameLocalTimeNextBusinessDay() {
        Instant due = Instant.parse("2026-11-20T17:00:00Z"); // 09:00 PST
        Instant next = PublishPolicy.nextBusinessDaySameTime(due, Instant.parse("2026-11-20T18:00:00Z"));
        assertThat(next).isEqualTo(Instant.parse("2026-11-21T17:00:00Z"));
        // 跨夏令时结束日（2026-11-01）：本地 09:00 → 次日本地 09:00，相差 25 小时
        Instant before = ZonedDateTime.parse("2026-10-31T09:00:00-07:00[America/Los_Angeles]")
                .toInstant();
        Instant after = PublishPolicy.nextBusinessDaySameTime(before, before);
        assertThat(after.atZone(PublishPolicy.BUSINESS_ZONE).getHour()).isEqualTo(9);
        assertThat(Duration.between(before, after)).isEqualTo(Duration.ofHours(25));
    }

    @Test
    void backoffDoublesFromOneMinuteUpToAnHourAndHonoursRetryAfter() {
        assertThat(PublishPolicy.backoff(1, null)).isEqualTo(Duration.ofMinutes(1));
        assertThat(PublishPolicy.backoff(2, null)).isEqualTo(Duration.ofMinutes(2));
        assertThat(PublishPolicy.backoff(6, null)).isEqualTo(Duration.ofMinutes(32));
        assertThat(PublishPolicy.backoff(7, null)).isEqualTo(Duration.ofHours(1));
        assertThat(PublishPolicy.backoff(30, null)).isEqualTo(Duration.ofHours(1));
        assertThat(PublishPolicy.backoff(1, Duration.ofMinutes(5))).isEqualTo(Duration.ofMinutes(5));
        assertThat(PublishPolicy.backoff(1, Duration.ofHours(3))).isEqualTo(Duration.ofHours(1));
    }
}
