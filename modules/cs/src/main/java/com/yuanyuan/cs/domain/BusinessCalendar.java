package com.yuanyuan.cs.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;

/**
 * 服务时间计时（客服 §6）：每天 open–close（按队列渠道配置的时区）计时，节假日整天不计时。纯函数；夏令时切换按当地钟面时间计算。
 * 没有配置服务时间的渠道由调用方退回自然时间。
 */
public final class BusinessCalendar {

    /** 向前最多找这么多天，防止配置异常（全年都是节假日）时死循环。 */
    private static final int MAX_DAYS = 400;

    private final ZoneId zone;
    private final LocalTime open;
    private final LocalTime close;
    private final Set<LocalDate> holidays;

    public BusinessCalendar(ZoneId zone, LocalTime open, LocalTime close, Set<LocalDate> holidays) {
        if (!open.isBefore(close)) {
            throw new IllegalArgumentException("business hours: open must be before close");
        }
        this.zone = zone;
        this.open = open;
        this.close = close;
        this.holidays = holidays == null ? Set.of() : holidays;
    }

    /** 从 start 起累计 minutes 个服务分钟后的时刻。 */
    public Instant add(Instant start, long minutes) {
        long remaining = minutes;
        ZonedDateTime cursor = start.atZone(zone);
        for (int i = 0; i < MAX_DAYS; i++) {
            LocalDate day = cursor.toLocalDate();
            if (!holidays.contains(day)) {
                ZonedDateTime dayOpen = day.atTime(open).atZone(zone);
                ZonedDateTime dayClose = day.atTime(close).atZone(zone);
                ZonedDateTime from = cursor.isAfter(dayOpen) ? cursor : dayOpen;
                if (from.isBefore(dayClose)) {
                    long available = Duration.between(from, dayClose).toMinutes();
                    if (remaining <= available) {
                        return from.plusMinutes(remaining).toInstant();
                    }
                    remaining -= available;
                }
            }
            cursor = day.plusDays(1).atStartOfDay(zone);
        }
        return start.plus(Duration.ofMinutes(minutes));
    }
}
