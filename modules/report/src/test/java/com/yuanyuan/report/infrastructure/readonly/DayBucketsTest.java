package com.yuanyuan.report.infrastructure.readonly;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.report.domain.BusinessDay;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** 业务日分桶（变更 iteration-4 #195）：边界按洛杉矶时区在 Java 里算，夏令时切换日为 25 / 23 小时。 */
class DayBucketsTest {

    @Test
    void fallBackDayIs25HoursAndNextDayStartsAt08Utc() {
        LocalDate day = LocalDate.of(2025, 11, 2);
        CrossModuleQueries.DayBuckets d =
                CrossModuleQueries.dayBuckets(BusinessDay.start(day), BusinessDay.end(day.plusDays(1)));
        assertThat(d.table()).startsWith("(VALUES ROW(").endsWith(") AS d (s, e)");
        assertThat(d.params())
                .containsExactly(
                        LocalDateTime.parse("2025-11-02T07:00"),
                        LocalDateTime.parse("2025-11-03T08:00"),
                        LocalDateTime.parse("2025-11-03T08:00"),
                        LocalDateTime.parse("2025-11-04T08:00"));
    }

    @Test
    void springForwardDayIs23Hours() {
        LocalDate day = LocalDate.of(2026, 3, 8);
        CrossModuleQueries.DayBuckets d = CrossModuleQueries.dayBuckets(BusinessDay.start(day), BusinessDay.end(day));
        assertThat(d.params())
                .containsExactly(LocalDateTime.parse("2026-03-08T08:00"), LocalDateTime.parse("2026-03-09T07:00"));
        assertThat(d.args()).hasSize(2);
        assertThat(d.paramsWith("x")).hasSize(3).endsWith("x");
    }

    @Test
    void fullYearHasOneRowPerDayAndEmptyPeriodMatchesNothing() {
        LocalDate from = LocalDate.of(2026, 1, 1);
        CrossModuleQueries.DayBuckets year =
                CrossModuleQueries.dayBuckets(BusinessDay.start(from), BusinessDay.end(from.plusDays(365)));
        assertThat(year.params()).hasSize(366 * 2);
        CrossModuleQueries.DayBuckets empty =
                CrossModuleQueries.dayBuckets(BusinessDay.start(from), BusinessDay.start(from));
        assertThat(empty.params()).hasSize(2);
        assertThat(empty.params().get(0)).isEqualTo(empty.params().get(1));
    }
}
