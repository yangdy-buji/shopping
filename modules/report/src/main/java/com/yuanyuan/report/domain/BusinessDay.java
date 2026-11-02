package com.yuanyuan.report.domain;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** 业务日（America/Los_Angeles，总纲 §11）与 UTC 窗口的换算。 */
public final class BusinessDay {

    public static final ZoneId ZONE = ZoneId.of("America/Los_Angeles");

    private BusinessDay() {}

    public static LocalDate of(Instant at) {
        return at.atZone(ZONE).toLocalDate();
    }

    /** 当前时刻的前一业务日。 */
    public static LocalDate previous(Clock clock) {
        return LocalDate.now(clock.withZone(ZONE)).minusDays(1);
    }

    /** 业务日开始时刻（含）。 */
    public static Instant start(LocalDate day) {
        return day.atStartOfDay(ZONE).toInstant();
    }

    /** 业务日结束时刻（不含，即次日开始）。 */
    public static Instant end(LocalDate day) {
        return start(day.plusDays(1));
    }

    /** DATETIME(3) UTC 列的比较值。 */
    public static LocalDateTime utc(Instant at) {
        return LocalDateTime.ofInstant(at, ZoneOffset.UTC);
    }
}
