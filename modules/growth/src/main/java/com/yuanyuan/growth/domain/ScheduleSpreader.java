package com.yuanyuan.growth.domain;

import com.yuanyuan.common.site.SiteContext;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 同一商品在不同平台的发布时间错开（引流页「排期」：把流量打散；sys_config {@code growth.schedule.min-gap}，缺省 PT2H）。
 *
 * <p>按希望时间（相同时按变体 id）依次安排：与已安排的时间、以及同商品的其他已排期变体（{@code occupied}）距离都不小于最小间隔，
 * 否则推到冲突时间 + 间隔，直到没有冲突。时间一律 UTC；「当日」按洛杉矶业务日（{@link #businessDay}）。
 */
public final class ScheduleSpreader {

    public static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    public record Request(long variantId, Instant desired) {}

    private ScheduleSpreader() {}

    /** @return 变体 id → 安排的时间（按入参顺序） */
    public static Map<Long, Instant> spread(List<Request> requests, List<Instant> occupied, Duration minGap) {
        if (minGap.isNegative()) {
            throw new IllegalArgumentException("minGap must not be negative");
        }
        List<Request> sorted = new ArrayList<>(requests);
        sorted.sort(Comparator.comparing(Request::desired).thenComparingLong(Request::variantId));
        List<Instant> taken = new ArrayList<>(occupied == null ? List.of() : occupied);
        Map<Long, Instant> out = new LinkedHashMap<>();
        for (Request r : sorted) {
            Instant t = r.desired();
            boolean moved = true;
            while (moved) {
                moved = false;
                for (Instant o : taken) {
                    if (Duration.between(o, t).abs().compareTo(minGap) < 0) {
                        t = o.plus(minGap);
                        moved = true;
                    }
                }
            }
            taken.add(t);
            out.put(r.variantId(), t);
        }
        Map<Long, Instant> ordered = new LinkedHashMap<>();
        for (Request r : requests) {
            ordered.put(r.variantId(), out.get(r.variantId()));
        }
        return ordered;
    }

    /** 洛杉矶业务日。 */
    public static LocalDate businessDay(Instant t) {
        return t.atZone(BUSINESS_ZONE).toLocalDate();
    }
}
