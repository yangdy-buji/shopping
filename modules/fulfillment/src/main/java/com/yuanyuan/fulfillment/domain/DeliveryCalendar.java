package com.yuanyuan.fulfillment.domain;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Set;

/**
 * 预计送达（履约与物流“交互校验补充：预计送达”）：
 *
 * <ol>
 *   <li>发货日：下单时间（仓库当地）在截单前则当天起算，否则顺延一天；起算日遇非工作日顺延，再加 handling_days 个工作日；
 *   <li>送达：发货日加时效表的最快 / 最慢工作日数。
 * </ol>
 *
 * 工作日 = 周一至周五且不是承运商假日。
 */
public final class DeliveryCalendar {

    private DeliveryCalendar() {}

    public record Estimate(LocalDate shipBy, LocalDate earliest, LocalDate latest, boolean beforeCutoff) {}

    public static Estimate estimate(
            Instant orderTime,
            ZoneId warehouseZone,
            LocalTime cutoff,
            int handlingDays,
            int minTransitDays,
            int maxTransitDays,
            Set<LocalDate> holidays) {
        Shipping s = shipping(orderTime, warehouseZone, cutoff, handlingDays, holidays);
        return new Estimate(
                s.shipBy(),
                addBusinessDays(s.shipBy(), Math.max(0, minTransitDays), holidays),
                addBusinessDays(s.shipBy(), Math.max(minTransitDays, maxTransitDays), holidays),
                s.beforeCutoff());
    }

    /**
     * 中国站：备货与在途都按自然日算，周末与节假日照常发货、派送（cn-#99、cn-#166）；发货日不晚于下单后 {@code maxShipHours} 小时所在的那天，
     * 备货天数配得更长也不放宽。
     */
    public static Estimate estimateCalendarTransit(
            Instant orderTime,
            ZoneId warehouseZone,
            LocalTime cutoff,
            int handlingDays,
            int minTransitDays,
            int maxTransitDays,
            int maxShipHours) {
        ZonedDateTime local = orderTime.atZone(warehouseZone);
        boolean beforeCutoff = cutoff != null && local.toLocalTime().isBefore(cutoff);
        LocalDate shipBy = local.toLocalDate().plusDays((beforeCutoff ? 0 : 1) + Math.max(0, handlingDays));
        LocalDate limit = local.plusHours(maxShipHours).toLocalDate();
        if (shipBy.isAfter(limit)) {
            shipBy = limit;
        }
        return new Estimate(
                shipBy,
                shipBy.plusDays(Math.max(0, minTransitDays)),
                shipBy.plusDays(Math.max(0, Math.max(minTransitDays, maxTransitDays))),
                beforeCutoff);
    }

    private record Shipping(LocalDate shipBy, boolean beforeCutoff) {}

    private static Shipping shipping(
            Instant orderTime, ZoneId warehouseZone, LocalTime cutoff, int handlingDays, Set<LocalDate> holidays) {
        ZonedDateTime local = orderTime.atZone(warehouseZone);
        boolean beforeCutoff = cutoff != null && local.toLocalTime().isBefore(cutoff);
        LocalDate start =
                beforeCutoff ? local.toLocalDate() : local.toLocalDate().plusDays(1);
        start = rollToBusinessDay(start, holidays);
        return new Shipping(addBusinessDays(start, Math.max(0, handlingDays), holidays), beforeCutoff);
    }

    public static boolean isBusinessDay(LocalDate d, Set<LocalDate> holidays) {
        return d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY && !holidays.contains(d);
    }

    static LocalDate rollToBusinessDay(LocalDate d, Set<LocalDate> holidays) {
        LocalDate r = d;
        while (!isBusinessDay(r, holidays)) {
            r = r.plusDays(1);
        }
        return r;
    }

    static LocalDate addBusinessDays(LocalDate d, int n, Set<LocalDate> holidays) {
        LocalDate r = d;
        int left = n;
        while (left > 0) {
            r = r.plusDays(1);
            if (isBusinessDay(r, holidays)) {
                left--;
            }
        }
        return r;
    }
}
