package com.yuanyuan.product.domain.price;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

/**
 * 每日价格快照（price_daily）：业务日按 America/Los_Angeles 自然日（夏令时切换日为 23 或 25 小时）。
 * <ul>
 *   <li>effective_price：当日时间加权价，只在有价格的时段内加权，四舍五入到分
 *   <li>regular_price：当日最后一个有价格时段的标准售价
 *   <li>on_sale：当日任一时段处于限时价（从严：计入“永久促销”判定）
 * </ul>
 */
public final class DailyPriceCalculator {

    public static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private DailyPriceCalculator() {}

    public record DailyPrice(Money effectivePrice, Money regularPrice, boolean onSale) {}

    /** 业务日的 UTC 起止 [start, end)。 */
    public static Instant dayStart(LocalDate bizDate) {
        return bizDate.atStartOfDay(BUSINESS_ZONE).toInstant();
    }

    /** 某时刻所在的业务日。 */
    public static LocalDate bizDateOf(Instant t) {
        return LocalDate.ofInstant(t, BUSINESS_ZONE);
    }

    /** 当日完全没有价格时为空。 */
    public static Optional<DailyPrice> compute(List<PriceLine> lines, LocalDate bizDate) {
        Instant start = dayStart(bizDate);
        Instant end = dayStart(bizDate.plusDays(1));
        TreeSet<Instant> points = new TreeSet<>(List.of(start, end));
        for (PriceLine l : lines) {
            addInside(points, l.startAt(), start, end);
            addInside(points, l.endAt(), start, end);
        }
        BigDecimal weighted = BigDecimal.ZERO;
        long pricedMillis = 0;
        boolean onSale = false;
        Money regular = null;
        Instant from = null;
        for (Instant to : points) {
            if (from != null) {
                Optional<EffectivePrice> p = EffectivePriceResolver.resolve(0, 0, lines, null, 0, from);
                if (p.isPresent()) {
                    long millis = Duration.between(from, to).toMillis();
                    weighted = weighted.add(p.get().unitPrice().amount().multiply(BigDecimal.valueOf(millis)));
                    pricedMillis += millis;
                    onSale |= p.get().source() == PriceSource.SALE;
                    regular = p.get().regularPrice();
                }
            }
            from = to;
        }
        if (pricedMillis == 0) {
            return Optional.empty();
        }
        Money effective = Money.of(
                weighted.divide(BigDecimal.valueOf(pricedMillis), 2, RoundingMode.HALF_UP), regular.currency());
        return Optional.of(new DailyPrice(effective, regular, onSale));
    }

    private static void addInside(TreeSet<Instant> points, Instant t, Instant start, Instant end) {
        if (t != null && t.isAfter(start) && t.isBefore(end)) {
            points.add(t);
        }
    }
}
