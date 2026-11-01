package com.yuanyuan.product.domain.price;

import static com.yuanyuan.product.domain.price.Lines.at;
import static com.yuanyuan.product.domain.price.Lines.regular;
import static com.yuanyuan.product.domain.price.Lines.sale;
import static com.yuanyuan.product.domain.price.Lines.usd;
import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.product.domain.price.DailyPriceCalculator.DailyPrice;
import com.yuanyuan.product.domain.price.ReferencePriceCalculator.DailyRecord;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DailyAndReferencePriceTest {

    static final LocalDate D = LocalDate.of(2026, 11, 10);

    @Test
    void businessDayIsLosAngelesMidnightToMidnight() {
        assertThat(DailyPriceCalculator.dayStart(D)).isEqualTo(at("2026-11-10T08:00:00Z"));
        // 07:59Z 仍是洛杉矶前一天
        assertThat(DailyPriceCalculator.bizDateOf(at("2026-11-10T07:59:59Z"))).isEqualTo(D.minusDays(1));
        assertThat(DailyPriceCalculator.bizDateOf(at("2026-11-10T08:00:00Z"))).isEqualTo(D);
    }

    @Test
    void noPriceAllDay() {
        assertThat(DailyPriceCalculator.compute(List.of(), D)).isEmpty();
        // 价格从次日才开始
        assertThat(DailyPriceCalculator.compute(List.of(regular(1, "10.00", at("2026-11-11T08:00:00Z"), null)), D))
                .isEmpty();
    }

    @Test
    void constantRegularPrice() {
        DailyPrice p = DailyPriceCalculator.compute(List.of(regular(1, "19.99", null, null)), D)
                .orElseThrow();
        assertThat(p.effectivePrice()).isEqualTo(usd("19.99"));
        assertThat(p.regularPrice()).isEqualTo(usd("19.99"));
        assertThat(p.onSale()).isFalse();
    }

    @Test
    void timeWeightedWithSaleForHalfTheDay() {
        Instant noon = at("2026-11-10T20:00:00Z"); // 洛杉矶 12:00
        var lines = List.of(regular(1, "100.00", null, null), sale(2, "50.00", noon, at("2026-11-12T00:00:00Z")));
        DailyPrice p = DailyPriceCalculator.compute(lines, D).orElseThrow();
        assertThat(p.effectivePrice()).isEqualTo(usd("75.00"));
        assertThat(p.regularPrice()).isEqualTo(usd("100.00"));
        assertThat(p.onSale()).isTrue();
    }

    @Test
    void weightingOnlyCoversPricedHoursAndRegularIsEndOfDay() {
        // 洛杉矶 18:00 首次设价 10.00，21:00 改为 13.00：6 小时有价，3h×10 + 3h×13 → 11.50
        Instant first = at("2026-11-11T02:00:00Z");
        Instant change = at("2026-11-11T05:00:00Z");
        var lines = List.of(regular(1, "10.00", first, change), regular(2, "13.00", change, null));
        DailyPrice p = DailyPriceCalculator.compute(lines, D).orElseThrow();
        assertThat(p.effectivePrice()).isEqualTo(usd("11.50"));
        assertThat(p.regularPrice()).isEqualTo(usd("13.00"));
    }

    @Test
    void daylightSavingFallBackDayHas25Hours() {
        // 2026-11-01 洛杉矶夏令时结束，当天 25 小时：前 1 小时 10.00，其后 24 小时 35.00 → (10 + 24×35) / 25 = 34.00
        LocalDate fallBack = LocalDate.of(2026, 11, 1);
        Instant start = DailyPriceCalculator.dayStart(fallBack);
        Instant end = DailyPriceCalculator.dayStart(fallBack.plusDays(1));
        assertThat(Duration.between(start, end)).isEqualTo(Duration.ofHours(25));
        Instant change = start.plus(Duration.ofHours(1));
        var lines = List.of(regular(1, "10.00", null, change), regular(2, "35.00", change, null));
        assertThat(DailyPriceCalculator.compute(lines, fallBack).orElseThrow().effectivePrice())
                .isEqualTo(usd("34.00"));
    }

    @Test
    void daylightSavingSpringForwardDayHas23Hours() {
        LocalDate springForward = LocalDate.of(2026, 3, 8);
        Instant start = DailyPriceCalculator.dayStart(springForward);
        assertThat(Duration.between(start, DailyPriceCalculator.dayStart(springForward.plusDays(1))))
                .isEqualTo(Duration.ofHours(23));
        Instant change = start.plus(Duration.ofHours(1));
        // 1h × 0 价格以外（无价）+ 22h × 23.00
        var lines = List.of(regular(1, "23.00", change, null));
        assertThat(DailyPriceCalculator.compute(lines, springForward)
                        .orElseThrow()
                        .effectivePrice())
                .isEqualTo(usd("23.00"));
    }

    static List<DailyRecord> days(
            LocalDate from, int n, String regular, String effective, boolean onSale, boolean onShelf) {
        List<DailyRecord> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(new DailyRecord(from.plusDays(i), usd(effective), usd(regular), onSale, onShelf));
        }
        return out;
    }

    @Test
    void wasPriceNeeds28EffectiveDays() {
        LocalDate asOf = LocalDate.of(2026, 12, 31);
        List<DailyRecord> d = new ArrayList<>(days(asOf.minusDays(29), 28, "100.00", "100.00", false, true));
        d.addAll(days(asOf.minusDays(1), 2, "100.00", "80.00", true, true));
        ReferencePrice r = ReferencePriceCalculator.compute(d, asOf);
        assertThat(r.wasPrice()).isEqualTo(usd("100.00"));
        assertThat(r.wasDays()).isEqualTo(28);
        assertThat(r.saleDays90()).isEqualTo(2);
        assertThat(r.wasEligible()).isTrue();

        List<DailyRecord> short27 = days(asOf.minusDays(26), 27, "100.00", "100.00", false, true);
        ReferencePrice none = ReferencePriceCalculator.compute(short27, asOf);
        assertThat(none.wasPrice()).isNull();
        assertThat(none.wasDays()).isZero();
        assertThat(none.wasEligible()).isFalse();
    }

    @Test
    void offShelfDaysAndDaysOutsideWindowDoNotCount() {
        LocalDate asOf = LocalDate.of(2026, 12, 31);
        List<DailyRecord> d = new ArrayList<>(days(asOf.minusDays(19), 20, "100.00", "100.00", false, true));
        d.addAll(days(asOf.minusDays(39), 20, "100.00", "100.00", false, false));
        // 窗口外（第 91 天之前）的 30 天
        d.addAll(days(asOf.minusDays(129), 30, "100.00", "100.00", false, true));
        // asOf 之后的数据也不计
        d.addAll(days(asOf.plusDays(1), 30, "100.00", "100.00", false, true));
        assertThat(ReferencePriceCalculator.compute(d, asOf).wasPrice()).isNull();
    }

    @Test
    void mostRecentQualifyingPriceWinsNotTheMedian() {
        LocalDate asOf = LocalDate.of(2026, 12, 31);
        List<DailyRecord> d = new ArrayList<>(days(asOf.minusDays(89), 40, "120.00", "120.00", false, true));
        d.addAll(days(asOf.minusDays(49), 30, "110.00", "110.00", false, true));
        d.addAll(days(asOf.minusDays(19), 20, "90.00", "90.00", false, true));
        ReferencePrice r = ReferencePriceCalculator.compute(d, asOf);
        assertThat(r.wasPrice()).isEqualTo(usd("110.00"));
        assertThat(r.wasDays()).isEqualTo(30);
    }

    @Test
    void earlierQualifyingPriceIsNotPickedOverLaterOne() {
        LocalDate asOf = LocalDate.of(2026, 12, 31);
        // 先 30 天 110，后 40 天 120：最近的是 120（迭代顺序与结果无关）
        List<DailyRecord> d = new ArrayList<>(days(asOf.minusDays(69), 30, "110.00", "110.00", false, true));
        d.addAll(days(asOf.minusDays(39), 40, "120.00", "120.00", false, true));
        assertThat(ReferencePriceCalculator.compute(d, asOf).wasPrice()).isEqualTo(usd("120.00"));
        List<DailyRecord> reversed = new ArrayList<>(d.reversed());
        assertThat(ReferencePriceCalculator.compute(reversed, asOf).wasPrice()).isEqualTo(usd("120.00"));
    }

    @Test
    void perpetualPromotionRemovesStrike() {
        LocalDate asOf = LocalDate.of(2026, 12, 31);
        List<DailyRecord> d = new ArrayList<>(days(asOf.minusDays(89), 44, "100.00", "100.00", false, true));
        d.addAll(days(asOf.minusDays(45), 46, "100.00", "79.00", true, true));
        ReferencePrice r = ReferencePriceCalculator.compute(d, asOf);
        assertThat(r.saleDays90()).isEqualTo(46);
        // 限时价一起计算：最近且 ≥ 28 天的是 79.00；永久促销不可用作划线价
        assertThat(r.wasPrice()).isEqualTo(Money.usd("79.00"));
        assertThat(r.wasEligible()).isFalse();
    }

    @Test
    void exactlyHalfOnSaleIsNotPerpetual() {
        LocalDate asOf = LocalDate.of(2026, 12, 31);
        List<DailyRecord> d = new ArrayList<>(days(asOf.minusDays(89), 45, "100.00", "100.00", false, true));
        d.addAll(days(asOf.minusDays(44), 45, "100.00", "79.00", true, true));
        ReferencePrice r = ReferencePriceCalculator.compute(d, asOf);
        assertThat(r.saleDays90()).isEqualTo(45);
        assertThat(r.wasPrice()).isEqualTo(usd("100.00"));
        assertThat(r.wasEligible()).isTrue();
    }
}
