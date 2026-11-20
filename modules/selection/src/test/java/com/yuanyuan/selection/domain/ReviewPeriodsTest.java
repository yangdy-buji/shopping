package com.yuanyuan.selection.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.selection.domain.ReviewPeriods.Period;
import java.time.LocalDate;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 复盘周期：第 7、14、30 天，之后每 30 天（平台 SPI X4，设计变更 platform-spi #662）。 */
class ReviewPeriodsTest {

    static final LocalDate LISTED = LocalDate.of(2026, 11, 1);

    @Test
    void periodsAreD7D14D30ThenEveryThirtyDays() {
        assertThat(ReviewPeriods.of(1)).isEqualTo(new Period(1, "D7", 7, 0));
        assertThat(ReviewPeriods.of(3).windowDays()).isEqualTo(30);
        Period m2 = ReviewPeriods.of(4);
        assertThat(m2.code()).isEqualTo("M2");
        assertThat(m2.days()).isEqualTo(60);
        assertThat(m2.windowStartDay()).isEqualTo(30);
        assertThat(m2.windowDays()).isEqualTo(30);
        assertThat(ReviewPeriods.of(5).code()).isEqualTo("M3");
        assertThat(ReviewPeriods.previous(ReviewPeriods.of(1))).isNull();
        assertThat(ReviewPeriods.previous(m2).code()).isEqualTo("D30");
        assertThatThrownBy(() -> ReviewPeriods.of(0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void duePeriodsSkipExistingAndStopAtToday() {
        assertThat(ReviewPeriods.due(LISTED, LISTED.plusDays(6), Set.of(), 3)).isEmpty();
        assertThat(ReviewPeriods.due(LISTED, LISTED.plusDays(7), Set.of(), 3))
                .extracting(Period::code)
                .containsExactly("D7");
        assertThat(ReviewPeriods.due(LISTED, LISTED.plusDays(31), Set.of("D7"), 3))
                .extracting(Period::code)
                .containsExactly("D14", "D30");
        assertThat(ReviewPeriods.due(LISTED, LISTED.plusDays(120), Set.of("D7", "D14", "D30"), 2))
                .extracting(Period::code)
                .containsExactly("M2", "M3");
        assertThat(ReviewPeriods.due(LISTED, LISTED.plusDays(120), Set.of(), 1))
                .extracting(Period::code)
                .containsExactly("D7");
    }
}
