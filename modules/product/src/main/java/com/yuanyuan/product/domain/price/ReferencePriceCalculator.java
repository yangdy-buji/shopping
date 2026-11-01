package com.yuanyuan.product.domain.price;

import com.yuanyuan.common.Money;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 前期价（价格模型“划线价规则”第 2、3 条；口径待律师确认）：
 * <ul>
 *   <li>观察窗口：截至 asOf（含）的 90 个业务日；只计 on_shelf = 1 的日子（下架或无货不计生效天数）
 *   <li>sale_days_90：窗口内 on_sale = 1 的天数；超过 45 天（一半）即“永久促销”
 *   <li>非永久促销：只看 on_sale = 0 的日子，按当日 regular_price 计天数（不用时间加权价，避免改价当日出现从未存在过的价格）
 *   <li>永久促销：限时价一起计算，按当日 effective_price 计天数；此时 was_eligible = 0，划线随之消失
 *   <li>was_price：生效不少于 28 天的价格中，最近一次出现的那个；没有则为空
 * </ul>
 */
public final class ReferencePriceCalculator {

    public static final int WINDOW_DAYS = 90;
    public static final int MIN_DAYS = 28;

    private ReferencePriceCalculator() {}

    public record DailyRecord(
            LocalDate bizDate, Money effectivePrice, Money regularPrice, boolean onSale, boolean onShelf) {}

    public static ReferencePrice compute(List<DailyRecord> days, LocalDate asOf) {
        LocalDate first = asOf.minusDays(WINDOW_DAYS - 1L);
        List<DailyRecord> window = days.stream()
                .filter(d -> d.onShelf()
                        && !d.bizDate().isBefore(first)
                        && !d.bizDate().isAfter(asOf))
                .toList();
        int saleDays = (int) window.stream().filter(DailyRecord::onSale).count();
        boolean perpetual = saleDays * 2 > WINDOW_DAYS;
        Map<Money, Integer> count = new HashMap<>();
        Map<Money, LocalDate> lastSeen = new HashMap<>();
        for (DailyRecord d : window) {
            if (!perpetual && d.onSale()) {
                continue;
            }
            Money price = perpetual ? d.effectivePrice() : d.regularPrice();
            count.merge(price, 1, Integer::sum);
            lastSeen.merge(price, d.bizDate(), (a, b) -> a.isAfter(b) ? a : b);
        }
        Money was = null;
        int wasDays = 0;
        LocalDate wasLast = null;
        for (Map.Entry<Money, Integer> e : count.entrySet()) {
            LocalDate last = lastSeen.get(e.getKey());
            if (e.getValue() >= MIN_DAYS && (wasLast == null || last.isAfter(wasLast))) {
                was = e.getKey();
                wasDays = e.getValue();
                wasLast = last;
            }
        }
        return new ReferencePrice(was, wasDays, saleDays, was != null && !perpetual);
    }
}
