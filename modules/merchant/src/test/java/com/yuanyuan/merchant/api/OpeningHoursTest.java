package com.yuanyuan.merchant.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.merchant.api.OpeningHours.Range;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 门店营业时间的计算（门店自提，cn-#144）。2026-12-28 是周一。 */
class OpeningHoursTest {

    private static final ZoneId CN = ZoneId.of("Asia/Shanghai");
    private static final Range MORNING = range("09:00", "12:00");
    private static final Range AFTERNOON = range("13:00", "18:00");

    private static Range range(String open, String close) {
        return new Range(LocalTime.parse(open), LocalTime.parse(close));
    }

    private static Instant at(String local) {
        return LocalDateTime.parse(local).atZone(CN).toInstant();
    }

    /** 周一到周六 9–12、13–18，周日休息。 */
    private static OpeningHours sixDays(LocalDate... closed) {
        Map<DayOfWeek, List<Range>> weekly = new EnumMap<>(DayOfWeek.class);
        for (DayOfWeek d : DayOfWeek.values()) {
            if (d != DayOfWeek.SUNDAY) {
                weekly.put(d, List.of(MORNING, AFTERNOON));
            }
        }
        return new OpeningHours(weekly, Set.of(closed));
    }

    @Test
    void openOnlyInsideTheRangesOfAnOpenDay() {
        OpeningHours h = sixDays(LocalDate.parse("2026-12-29"));
        assertThat(h.isOpen(at("2026-12-28T09:00:00"), CN)).isTrue();
        assertThat(h.isOpen(at("2026-12-28T08:59:59"), CN)).isFalse();
        assertThat(h.isOpen(at("2026-12-28T12:30:00"), CN)).isFalse();
        assertThat(h.isOpen(at("2026-12-28T18:00:00"), CN)).isFalse();
        assertThat(h.isOpen(at("2026-12-29T10:00:00"), CN)).isFalse();
        assertThat(h.isOpen(at("2027-01-03T10:00:00"), CN)).isFalse();
    }

    @Test
    void preparationCountsOnlyOpenTime() {
        OpeningHours h = sixDays();
        Duration two = Duration.ofHours(2);
        assertThat(h.plusOpenTime(at("2026-12-28T09:30:00"), two, CN)).isEqualTo(at("2026-12-28T11:30:00"));
        // 跨午休
        assertThat(h.plusOpenTime(at("2026-12-28T11:00:00"), two, CN)).isEqualTo(at("2026-12-28T14:00:00"));
        // 打烊后下单：从下一个营业时段算
        assertThat(h.plusOpenTime(at("2026-12-28T20:00:00"), two, CN)).isEqualTo(at("2026-12-29T11:00:00"));
        // 跨夜，且跳过临时停业日
        assertThat(sixDays(LocalDate.parse("2026-12-29")).plusOpenTime(at("2026-12-28T17:00:00"), two, CN))
                .isEqualTo(at("2026-12-30T10:00:00"));
        // 恰好在关门时备好
        assertThat(h.plusOpenTime(at("2026-12-28T16:00:00"), two, CN)).isEqualTo(at("2026-12-28T18:00:00"));
    }

    @Test
    void holdDaysCountOpenDaysAfterTheReadyDay() {
        // 备好当天不计，之后 7 个营业日：周二到周六 5 天、跳过周日、下周一、周二
        assertThat(sixDays().holdDeadline(at("2026-12-28T11:00:00"), 7, CN)).isEqualTo(at("2027-01-05T18:00:00"));
        assertThat(sixDays(LocalDate.parse("2027-01-01")).holdDeadline(at("2026-12-28T11:00:00"), 7, CN))
                .isEqualTo(at("2027-01-06T18:00:00"));
    }

    @Test
    void neverOpenGivesNoAnswerInsteadOfLooping() {
        OpeningHours none = new OpeningHours(Map.of(), Set.of());
        assertThat(none.plusOpenTime(at("2026-12-28T11:00:00"), Duration.ofHours(1), CN))
                .isNull();
        assertThat(none.holdDeadline(at("2026-12-28T11:00:00"), 7, CN)).isNull();
        assertThat(none.isEmpty()).isTrue();
    }

    @Test
    void rangesMustBeOrderedAndNotOverlap() {
        assertThatThrownBy(() -> range("18:00", "09:00")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OpeningHours(
                        Map.of(DayOfWeek.MONDAY, List.of(range("09:00", "13:00"), range("12:00", "18:00"))), Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
        // 顺序不要求，内部排好
        assertThat(new OpeningHours(Map.of(DayOfWeek.MONDAY, List.of(AFTERNOON, MORNING)), Set.of())
                        .weekly()
                        .get(DayOfWeek.MONDAY))
                .containsExactly(MORNING, AFTERNOON);
    }

    @Test
    void staffedHoursMustStayInsideBusinessHours() {
        OpeningHours business = sixDays();
        OpeningHours staffed = new OpeningHours(Map.of(DayOfWeek.MONDAY, List.of(range("10:00", "11:30"))), Set.of());
        assertThat(business.contains(staffed)).isTrue();
        assertThat(business.contains(
                        new OpeningHours(Map.of(DayOfWeek.MONDAY, List.of(range("11:00", "14:00"))), Set.of())))
                .isFalse();
        assertThat(business.contains(new OpeningHours(Map.of(DayOfWeek.SUNDAY, List.of(MORNING)), Set.of())))
                .isFalse();
    }

    @Test
    void nextDayReadyFollowsCutoffAndSkipsClosedDays() {
        ZoneId zone = ZoneId.of("Asia/Shanghai");
        LocalDate mon = LocalDate.of(2027, 1, 4);
        Map<DayOfWeek, List<OpeningHours.Range>> week = new java.util.EnumMap<>(DayOfWeek.class);
        for (DayOfWeek d : DayOfWeek.values()) {
            week.put(d, List.of(new OpeningHours.Range(LocalTime.of(10, 0), LocalTime.of(17, 0))));
        }
        OpeningHours h = new OpeningHours(week, Set.of(mon.plusDays(3)));
        LocalTime cutoff = LocalTime.of(23, 0);
        LocalTime ready = LocalTime.of(13, 0);
        java.util.function.BiFunction<LocalDate, LocalTime, java.time.LocalDateTime> at =
                (d, t) -> h.nextDayReady(d.atTime(t).atZone(zone).toInstant(), cutoff, ready, zone)
                        .atZone(zone)
                        .toLocalDateTime();
        assertThat(at.apply(mon, LocalTime.of(0, 1))).isEqualTo(mon.plusDays(1).atTime(13, 0));
        assertThat(at.apply(mon, LocalTime.of(22, 59, 59)))
                .isEqualTo(mon.plusDays(1).atTime(13, 0));
        assertThat(at.apply(mon, cutoff)).isEqualTo(mon.plusDays(2).atTime(13, 0));
        // 周四停业：周三截单前付款的顺延到周五
        assertThat(at.apply(mon.plusDays(2), LocalTime.NOON))
                .isEqualTo(mon.plusDays(4).atTime(13, 0));
        assertThat(OpeningHours.none().nextDayReady(Instant.now(), cutoff, ready, zone))
                .isNull();
    }
}
