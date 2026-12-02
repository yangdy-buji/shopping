package com.yuanyuan.report.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** 业务日按站点时区切日（中国站设计 §5.2 验收，变更 cn-#2）：美国站洛杉矶边界不变，中国站按北京时间 0 点切日、无夏令时。 */
class BusinessDayZoneTest {

    static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    static final ZoneId LOS_ANGELES = ZoneId.of("America/Los_Angeles");

    @Test
    void usSiteDefaultsToLosAngeles() {
        assertThat(BusinessDay.ZONE).isEqualTo(LOS_ANGELES);
        assertThat(BusinessDay.of(Instant.parse("2026-12-02T07:59:59Z"))).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(BusinessDay.of(Instant.parse("2026-12-02T08:00:00Z"))).isEqualTo(LocalDate.of(2026, 12, 2));
    }

    @Test
    void chinaSiteSplitsDaysAtBeijingMidnight() {
        LocalDate d = LocalDate.of(2026, 12, 2);
        assertThat(BusinessDay.start(d, SHANGHAI)).isEqualTo(Instant.parse("2026-12-01T16:00:00Z"));
        assertThat(BusinessDay.end(d, SHANGHAI)).isEqualTo(Instant.parse("2026-12-02T16:00:00Z"));
        assertThat(BusinessDay.of(Instant.parse("2026-12-01T15:59:59.999Z"), SHANGHAI))
                .isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(BusinessDay.of(Instant.parse("2026-12-01T16:00:00Z"), SHANGHAI))
                .isEqualTo(d);
        // 同一时刻两站业务日不同：UTC 2026-12-01 20:00 在洛杉矶是 12-01，在北京已是 12-02
        Instant t = Instant.parse("2026-12-01T20:00:00Z");
        assertThat(BusinessDay.of(t, LOS_ANGELES)).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(BusinessDay.of(t, SHANGHAI)).isEqualTo(d);
        assertThat(BusinessDay.previous(Clock.fixed(t, ZoneOffset.UTC), SHANGHAI))
                .isEqualTo(LocalDate.of(2026, 12, 1));
    }

    @Test
    void chinaDaysAreAlways24HoursWhileLosAngelesHasDstDays() {
        LocalDate dstStart = LocalDate.of(2027, 3, 14);
        assertThat(java.time.Duration.between(
                        BusinessDay.start(dstStart, LOS_ANGELES), BusinessDay.end(dstStart, LOS_ANGELES)))
                .hasHours(23);
        assertThat(java.time.Duration.between(
                        BusinessDay.start(dstStart, SHANGHAI), BusinessDay.end(dstStart, SHANGHAI)))
                .hasHours(24);
    }
}
