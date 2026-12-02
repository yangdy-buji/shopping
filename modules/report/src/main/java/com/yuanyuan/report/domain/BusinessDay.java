package com.yuanyuan.report.domain;

import com.yuanyuan.common.site.SiteContext;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * 业务日（站点业务日时区 {@code shop.site.business-zone}：美国站 America/Los_Angeles，中国站 Asia/Shanghai；总纲 §11、中国站设计
 * §5.2，变更 cn-#2）与 UTC 窗口的换算。带 {@link ZoneId} 参数的重载只给测试与跨站核对用，业务代码用不带时区的版本。
 */
public final class BusinessDay {

    /** 本进程的业务日时区（启动时由站点参数定，进程内不变）。 */
    public static final ZoneId ZONE = SiteContext.businessZone();

    private BusinessDay() {}

    public static LocalDate of(Instant at) {
        return of(at, ZONE);
    }

    public static LocalDate of(Instant at, ZoneId zone) {
        return at.atZone(zone).toLocalDate();
    }

    /** 当前时刻的前一业务日。 */
    public static LocalDate previous(Clock clock) {
        return previous(clock, ZONE);
    }

    public static LocalDate previous(Clock clock, ZoneId zone) {
        return LocalDate.now(clock.withZone(zone)).minusDays(1);
    }

    /** 业务日开始时刻（含）。 */
    public static Instant start(LocalDate day) {
        return start(day, ZONE);
    }

    public static Instant start(LocalDate day, ZoneId zone) {
        return day.atStartOfDay(zone).toInstant();
    }

    /** 业务日结束时刻（不含，即次日开始）。 */
    public static Instant end(LocalDate day) {
        return end(day, ZONE);
    }

    public static Instant end(LocalDate day, ZoneId zone) {
        return start(day.plusDays(1), zone);
    }

    /** DATETIME(3) UTC 列的比较值。 */
    public static LocalDateTime utc(Instant at) {
        return LocalDateTime.ofInstant(at, ZoneOffset.UTC);
    }
}
