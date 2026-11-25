package com.yuanyuan.chat.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.chat.api.ChatPresenceApi.BusinessHoursSetting;
import com.yuanyuan.chat.api.ChatPresenceApi.DayHours;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class ChatBusinessHoursTest {

    static final BusinessHoursSetting HOURS = new BusinessHoursSetting(
            "Asia/Shanghai",
            List.of(new DayHours("MON", "09:00", "18:00"), new DayHours("FRI", "09:00", "18:00")),
            List.of("2026-11-30"));

    @Test
    void nextOpeningSkipsClosedDaysAndHolidays() {
        // 2026-11-27 是周五：开始前、接待中、结束后（下周一 11-30 是节假日 → 下周五 12-04）
        assertThat(ChatBusinessHours.nextOpenAt(HOURS, Instant.parse("2026-11-27T00:30:00Z")))
                .isEqualTo("2026-11-27T01:00:00Z");
        assertThat(ChatBusinessHours.nextOpenAt(HOURS, Instant.parse("2026-11-27T01:00:00Z")))
                .isNull();
        assertThat(ChatBusinessHours.nextOpenAt(HOURS, Instant.parse("2026-11-27T10:00:00Z")))
                .isEqualTo("2026-12-04T01:00:00Z");
    }

    @Test
    void validation() {
        assertThat(ChatBusinessHours.valid(HOURS)).isTrue();
        for (BusinessHoursSetting bad : List.of(
                new BusinessHoursSetting("Nowhere/X", HOURS.days(), List.of()),
                new BusinessHoursSetting(null, HOURS.days(), List.of()),
                new BusinessHoursSetting("UTC", List.of(), List.of()),
                new BusinessHoursSetting("UTC", List.of(new DayHours("MON", "18:00", "09:00")), List.of()),
                new BusinessHoursSetting("UTC", List.of(new DayHours("MON", "25:00", "26:00")), List.of()),
                new BusinessHoursSetting("UTC", List.of(new DayHours("XXX", "09:00", "18:00")), List.of()),
                new BusinessHoursSetting(
                        "UTC",
                        List.of(new DayHours("MON", "09:00", "10:00"), new DayHours("MON", "11:00", "12:00")),
                        List.of()),
                new BusinessHoursSetting("UTC", HOURS.days(), List.of("2026-13-01")))) {
            assertThat(ChatBusinessHours.valid(bad)).as(bad.toString()).isFalse();
        }
    }
}
