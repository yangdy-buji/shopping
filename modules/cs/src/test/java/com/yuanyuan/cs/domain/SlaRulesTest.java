package com.yuanyuan.cs.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SlaRulesTest {

    static final ZoneId NY = ZoneId.of("America/New_York");
    final BusinessCalendar chat =
            new BusinessCalendar(NY, LocalTime.of(8, 0), LocalTime.of(20, 0), Set.of(LocalDate.of(2026, 12, 25)));

    /** 2026-11-04 12:00 美东（UTC-5，已过夏令时）。 */
    static final Instant NOON = Instant.parse("2026-11-04T17:00:00Z");

    @Test
    void withinHoursJustAddsMinutes() {
        assertThat(chat.add(NOON, 10)).isEqualTo(Instant.parse("2026-11-04T17:10:00Z"));
    }

    @Test
    void outsideHoursWaitsForOpen() {
        // 美东 22:00 建单，次日 08:10 到期
        assertThat(chat.add(Instant.parse("2026-11-05T03:00:00Z"), 10))
                .isEqualTo(Instant.parse("2026-11-05T13:10:00Z"));
        // 19:55 建单，当天剩 5 分钟，次日 08:05 到期
        assertThat(chat.add(Instant.parse("2026-11-05T00:55:00Z"), 10))
                .isEqualTo(Instant.parse("2026-11-05T13:05:00Z"));
    }

    @Test
    void holidaySkippedWholeDay() {
        // 12-24 19:55 美东，12-25 节假日，12-26 08:05 到期
        assertThat(chat.add(Instant.parse("2026-12-25T00:55:00Z"), 10))
                .isEqualTo(Instant.parse("2026-12-26T13:05:00Z"));
    }

    @Test
    void daylightSavingEndKeepsWallClockHours() {
        // 2026-11-01 美东夏令时结束：当天 08:00 是 UTC-5。10-31 19:55（UTC-4）建单 → 11-01 08:05（UTC-5）
        assertThat(chat.add(Instant.parse("2026-10-31T23:55:00Z"), 10))
                .isEqualTo(Instant.parse("2026-11-01T13:05:00Z"));
    }

    @Test
    void remainingMinutesAcrossNights() {
        Instant from = Instant.parse("2026-11-05T00:00:00Z"); // 11-04 19:00 美东
        Instant to = Instant.parse("2026-11-05T14:00:00Z"); // 11-05 09:00 美东
        assertThat(chat.minutesBetween(from, to)).isEqualTo(120);
        assertThat(chat.minutesBetween(to, from)).isZero();
        // 计算与 add 互逆：暂停恢复后把剩余服务分钟加回去
        assertThat(chat.add(from, chat.minutesBetween(from, to))).isEqualTo(to);
    }

    @Test
    void breachSkipsPausedAndPrefersFirstResponse() {
        Instant past = NOON.minusSeconds(60);
        Instant future = NOON.plusSeconds(60);
        assertThat(SlaRules.breach(past, past, null, NOON)).contains(SlaRules.FIRST_RESPONSE);
        assertThat(SlaRules.breach(null, past, null, NOON)).contains(SlaRules.RESOLVE);
        assertThat(SlaRules.breach(future, future, null, NOON)).isEmpty();
        assertThat(SlaRules.breach(past, past, past, NOON)).isEmpty();
        assertThat(SlaRules.breach(null, null, null, NOON)).isEmpty();
    }

    @Test
    void reEscalationWaitsForTheInterval() {
        Duration gap = Duration.ofHours(4);
        assertThat(SlaRules.dueForNext(0, null, gap, NOON)).isTrue();
        assertThat(SlaRules.dueForNext(1, NOON.minus(Duration.ofHours(3)), gap, NOON))
                .isFalse();
        assertThat(SlaRules.dueForNext(1, NOON.minus(gap), gap, NOON)).isTrue();
    }

    @Test
    void stepsAreLookedUpByLevel() {
        List<SlaRules.Step> steps = List.of(new SlaRules.Step(1, "CS_LEAD"), new SlaRules.Step(2, "CS_MANAGER"));
        assertThat(SlaRules.stepFor(2, steps).orElseThrow().notifyRole()).isEqualTo("CS_MANAGER");
        assertThat(SlaRules.stepFor(3, steps)).isEmpty();
    }

    @Test
    void assignmentModes() {
        Instant t = NOON;
        List<SlaRules.Candidate> c = List.of(
                new SlaRules.Candidate(1, t, 5),
                new SlaRules.Candidate(2, t.minusSeconds(60), 2),
                new SlaRules.Candidate(3, null, 9));
        assertThat(SlaRules.pick("ROUND_ROBIN", c)).contains(3L);
        assertThat(SlaRules.pick("LEAST_LOAD", c)).contains(2L);
        assertThat(SlaRules.pick("MANUAL", c)).isEmpty();
        assertThat(SlaRules.pick(null, c)).isEmpty();
        assertThat(SlaRules.pick("ROUND_ROBIN", List.of())).isEmpty();
        // 负载相同取最久没分派的
        assertThat(SlaRules.pick(
                        "LEAST_LOAD", List.of(new SlaRules.Candidate(1, t, 1), new SlaRules.Candidate(2, null, 1))))
                .contains(2L);
    }
}
