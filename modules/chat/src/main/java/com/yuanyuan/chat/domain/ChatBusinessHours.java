package com.yuanyuan.chat.domain;

import com.yuanyuan.chat.api.ChatPresenceApi.BusinessHoursSetting;
import com.yuanyuan.chat.api.ChatPresenceApi.DayHours;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 人工接待时间（只用于展示下次接待时间；是否有人工以真实在线为准）。 */
public final class ChatBusinessHours {

    /** 向后找下次开始时间的天数。 */
    static final int LOOKAHEAD_DAYS = 60;

    private static final Map<String, DayOfWeek> DAYS = Map.of(
            "MON", DayOfWeek.MONDAY,
            "TUE", DayOfWeek.TUESDAY,
            "WED", DayOfWeek.WEDNESDAY,
            "THU", DayOfWeek.THURSDAY,
            "FRI", DayOfWeek.FRIDAY,
            "SAT", DayOfWeek.SATURDAY,
            "SUN", DayOfWeek.SUNDAY);

    private ChatBusinessHours() {}

    /** 时区与日期存在、每天最多一段、开始早于结束、至少一天。 */
    public static boolean valid(BusinessHoursSetting s) {
        if (s.timezone() == null
                || s.days().isEmpty()
                || s.days().size() > 7
                || s.holidays().size() > 200) {
            return false;
        }
        try {
            ZoneId.of(s.timezone());
            s.holidays().forEach(LocalDate::parse);
            Set<String> seen = new HashSet<>();
            for (DayHours d : s.days()) {
                if (d.day() == null || !DAYS.containsKey(d.day()) || !seen.add(d.day())) {
                    return false;
                }
                if (d.open() == null
                        || d.close() == null
                        || !d.open().matches("\\d{2}:\\d{2}")
                        || !d.close().matches("\\d{2}:\\d{2}")
                        || !LocalTime.parse(d.open()).isBefore(LocalTime.parse(d.close()))) {
                    return false;
                }
            }
            return true;
        } catch (DateTimeException e) {
            return false;
        }
    }

    /** 不在接待时间内时的下次开始时间；在接待时间内或找不到为 null。 */
    public static Instant nextOpenAt(BusinessHoursSetting s, Instant now) {
        ZoneId zone = ZoneId.of(s.timezone());
        ZonedDateTime at = now.atZone(zone);
        for (int i = 0; i <= LOOKAHEAD_DAYS; i++) {
            LocalDate date = at.toLocalDate().plusDays(i);
            if (s.holidays().contains(date.toString())) {
                continue;
            }
            for (DayHours d : s.days()) {
                if (DAYS.get(d.day()) != date.getDayOfWeek()) {
                    continue;
                }
                Instant open =
                        date.atTime(LocalTime.parse(d.open())).atZone(zone).toInstant();
                Instant close =
                        date.atTime(LocalTime.parse(d.close())).atZone(zone).toInstant();
                if (now.isBefore(open)) {
                    return open;
                }
                if (now.isBefore(close)) {
                    return null;
                }
            }
        }
        return null;
    }
}
