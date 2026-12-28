package com.yuanyuan.merchant.api;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 门店的每周营业时段与临时停业日期（门店自提，cn-#144；设计 24 页 §5.2、§5.5）。纯计算，时间按门店时区。
 *
 * @param weekly 每个星期几的时段，按开门时间排好、互不重叠、不跨夜；没有的星期几为休息
 * @param closedDates 临时停业日期（春节、盘点等），优先于每周时段
 */
public record OpeningHours(Map<DayOfWeek, List<Range>> weekly, Set<LocalDate> closedDates) {

    /** 向后找营业时段的最多天数：超过即视为不营业，避免没有时段时无限循环。 */
    private static final int MAX_DAYS = 400;

    /** [open, close)，不跨夜。 */
    public record Range(LocalTime open, LocalTime close) {
        public Range {
            if (open == null || close == null || !open.isBefore(close)) {
                throw new IllegalArgumentException("opening range must start before it ends");
            }
        }
    }

    public OpeningHours {
        Map<DayOfWeek, List<Range>> sorted = new EnumMap<>(DayOfWeek.class);
        if (weekly != null) {
            weekly.forEach((day, ranges) -> {
                if (ranges == null || ranges.isEmpty()) {
                    return;
                }
                List<Range> r = ranges.stream()
                        .sorted(Comparator.comparing(Range::open))
                        .toList();
                for (int i = 1; i < r.size(); i++) {
                    if (r.get(i).open().isBefore(r.get(i - 1).close())) {
                        throw new IllegalArgumentException("opening ranges overlap on " + day);
                    }
                }
                sorted.put(day, r);
            });
        }
        weekly = Collections.unmodifiableMap(sorted);
        closedDates = closedDates == null ? Set.of() : Set.copyOf(closedDates);
    }

    public static OpeningHours none() {
        return new OpeningHours(Map.of(), Set.of());
    }

    /** 一周都没有营业时段。 */
    public boolean isEmpty() {
        return weekly.isEmpty();
    }

    public boolean isOpen(Instant at, ZoneId zone) {
        ZonedDateTime t = at.atZone(zone);
        LocalTime time = t.toLocalTime();
        return ranges(t.toLocalDate()).stream().anyMatch(r -> !time.isBefore(r.open()) && time.isBefore(r.close()));
    }

    /** 从 from 起累计 work 的营业时间后的时刻（预计备好时间）；没有营业时段返回 null。 */
    public Instant plusOpenTime(Instant from, Duration work, ZoneId zone) {
        LocalDate first = from.atZone(zone).toLocalDate();
        Duration left = work;
        for (int i = 0; i < MAX_DAYS; i++) {
            LocalDate day = first.plusDays(i);
            for (Range r : ranges(day)) {
                Instant open = day.atTime(r.open()).atZone(zone).toInstant();
                Instant close = day.atTime(r.close()).atZone(zone).toInstant();
                Instant start = open.isBefore(from) ? from : open;
                if (!start.isBefore(close)) {
                    continue;
                }
                Duration available = Duration.between(start, close);
                if (left.compareTo(available) <= 0) {
                    return start.plus(left);
                }
                left = left.minus(available);
            }
        }
        return null;
    }

    /**
     * 当天截单、次日到货的可取时间：截单前付款算当天的单，否则算次日；从算单日的下一天起找第一个营业日，取 readyTime
     * （落在两段营业之间时取下一段开门时间，已打烊则顺延）。没有营业时段返回 null。
     */
    public Instant nextDayReady(Instant paidAt, LocalTime cutoff, LocalTime readyTime, ZoneId zone) {
        ZonedDateTime paid = paidAt.atZone(zone);
        LocalDate orderDay = paid.toLocalTime().isBefore(cutoff)
                ? paid.toLocalDate()
                : paid.toLocalDate().plusDays(1);
        for (int i = 1; i <= MAX_DAYS; i++) {
            LocalDate day = orderDay.plusDays(i);
            for (Range r : ranges(day)) {
                if (readyTime.isBefore(r.close())) {
                    LocalTime at = readyTime.isBefore(r.open()) ? r.open() : readyTime;
                    return day.atTime(at).atZone(zone).toInstant();
                }
            }
        }
        return null;
    }

    /** 最晚取货时间：备好当天不计，之后第 openDays 个营业日的关门时间；没有营业时段返回 null。 */
    public Instant holdDeadline(Instant readyAt, int openDays, ZoneId zone) {
        LocalDate ready = readyAt.atZone(zone).toLocalDate();
        int counted = 0;
        for (int i = 1; i <= MAX_DAYS; i++) {
            LocalDate day = ready.plusDays(i);
            List<Range> r = ranges(day);
            if (!r.isEmpty() && ++counted >= openDays) {
                return day.atTime(r.getLast().close()).atZone(zone).toInstant();
            }
        }
        return null;
    }

    /** other 的每个时段都落在本营业时间的某一个时段内（店员在店时间的校验，不比较停业日期）。 */
    public boolean contains(OpeningHours other) {
        return other.weekly().entrySet().stream()
                .allMatch(e -> e.getValue().stream()
                        .allMatch(o -> weekly.getOrDefault(e.getKey(), List.of()).stream()
                                .anyMatch(r -> !o.open().isBefore(r.open())
                                        && !o.close().isAfter(r.close()))));
    }

    private List<Range> ranges(LocalDate day) {
        return closedDates.contains(day) ? List.of() : weekly.getOrDefault(day.getDayOfWeek(), List.of());
    }
}
