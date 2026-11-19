package com.yuanyuan.growth.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ScheduleSpreaderTest {

    static final Duration GAP = Duration.ofHours(2);

    @Test
    void sameProductThreePlatformsAreAtLeastTwoHoursApart() {
        Instant t = Instant.parse("2026-12-01T17:00:00Z");
        Map<Long, Instant> r = ScheduleSpreader.spread(
                List.of(
                        new ScheduleSpreader.Request(3, t),
                        new ScheduleSpreader.Request(1, t),
                        new ScheduleSpreader.Request(2, t)),
                List.of(),
                GAP);
        assertThat(r.keySet()).containsExactly(3L, 1L, 2L);
        assertThat(r.get(1L)).isEqualTo(t);
        assertThat(r.get(2L)).isEqualTo(t.plus(GAP));
        assertThat(r.get(3L)).isEqualTo(t.plus(GAP.multipliedBy(2)));
        assertPairwiseGap(r.values(), List.of());
    }

    @Test
    void alreadyFarEnoughApartIsKept() {
        Instant a = Instant.parse("2026-12-01T10:00:00Z");
        Instant b = a.plus(Duration.ofHours(5));
        Map<Long, Instant> r = ScheduleSpreader.spread(
                List.of(new ScheduleSpreader.Request(1, a), new ScheduleSpreader.Request(2, b)), List.of(), GAP);
        assertThat(r).containsEntry(1L, a).containsEntry(2L, b);
    }

    @Test
    void avoidsSlotsOfOtherScheduledPostsOfTheSameProduct() {
        Instant t = Instant.parse("2026-12-01T17:00:00Z");
        List<Instant> occupied = List.of(t.plus(Duration.ofMinutes(30)), t.plus(Duration.ofHours(2)));
        Map<Long, Instant> r = ScheduleSpreader.spread(List.of(new ScheduleSpreader.Request(1, t)), occupied, GAP);
        assertPairwiseGap(r.values(), occupied);
        assertThat(r.get(1L)).isEqualTo(t.plus(Duration.ofHours(4)));
    }

    @Test
    void crossesTheLosAngelesBusinessDayBoundary() {
        // 洛杉矶 2026-12-01 23:30（PST = UTC-8）→ 推后 2 小时后是 12-02 的业务日
        Instant late = Instant.parse("2026-12-02T07:30:00Z");
        assertThat(ScheduleSpreader.businessDay(late)).isEqualTo(LocalDate.parse("2026-12-01"));
        Map<Long, Instant> r = ScheduleSpreader.spread(
                List.of(new ScheduleSpreader.Request(1, late), new ScheduleSpreader.Request(2, late)), List.of(), GAP);
        assertThat(ScheduleSpreader.businessDay(r.get(1L))).isEqualTo(LocalDate.parse("2026-12-01"));
        assertThat(ScheduleSpreader.businessDay(r.get(2L))).isEqualTo(LocalDate.parse("2026-12-02"));
        assertThat(r.get(2L)).isEqualTo(Instant.parse("2026-12-02T09:30:00Z"));
    }

    @Test
    void zeroGapKeepsDesiredTimes() {
        Instant t = Instant.parse("2026-12-01T17:00:00Z");
        Map<Long, Instant> r = ScheduleSpreader.spread(
                List.of(new ScheduleSpreader.Request(1, t), new ScheduleSpreader.Request(2, t)),
                List.of(),
                Duration.ZERO);
        assertThat(r.values()).containsOnly(t);
    }

    /** 每个安排的时间与其他安排的时间、已占用的时间都至少隔 GAP（已占用的时间之间不管）。 */
    private static void assertPairwiseGap(java.util.Collection<Instant> assigned, List<Instant> occupied) {
        List<Instant> mine = new ArrayList<>(assigned);
        for (int i = 0; i < mine.size(); i++) {
            List<Instant> others = new ArrayList<>(occupied);
            for (int j = 0; j < mine.size(); j++) {
                if (j != i) {
                    others.add(mine.get(j));
                }
            }
            for (Instant o : others) {
                assertThat(Duration.between(o, mine.get(i)).abs()).isGreaterThanOrEqualTo(GAP);
            }
        }
    }
}
