package com.yuanyuan.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 限额判定（平台 SPI 计划 N2 步骤 3）。 */
class LimitCheckTest {

    static final LocalDate THURSDAY = LocalDate.of(2026, 11, 19);

    static LimitSpec spec() {
        Map<String, LimitKind> keys = new LinkedHashMap<>();
        keys.put("perDay", LimitKind.COUNT_PER_DAY);
        keys.put("perDayAmount", LimitKind.AMOUNT_PER_DAY);
        keys.put("maxAmount", LimitKind.AMOUNT_PER_CALL);
        keys.put("maxPercent", LimitKind.MAGNITUDE_MAX);
        keys.put("perProductPerWeek", LimitKind.COUNT_PER_TARGET_PER_WEEK);
        return new LimitSpec(keys);
    }

    static DryRunResult usage(String amount, String magnitude) {
        return new DryRunResult("product:7", "x", Map.of(), new BigDecimal(amount), new BigDecimal(magnitude));
    }

    @Test
    void unsetKeysAreUnlimited() {
        LimitCheck.Plan plan = LimitCheck.plan(spec(), Map.of(), usage("100", "50"), THURSDAY);
        assertThat(plan.violation()).isEmpty();
        assertThat(plan.reservations()).isEmpty();
    }

    @Test
    void perCallLimitsAreCheckedOnTheSpot() {
        assertThat(LimitCheck.plan(spec(), Map.of("maxAmount", new BigDecimal("10")), usage("10.01", "0"), THURSDAY)
                        .violation())
                .contains("maxAmount");
        assertThat(LimitCheck.plan(spec(), Map.of("maxPercent", new BigDecimal("5")), usage("0", "-6"), THURSDAY)
                        .violation())
                .contains("maxPercent");
        assertThat(LimitCheck.plan(spec(), Map.of("maxPercent", new BigDecimal("5")), usage("0", "5"), THURSDAY)
                        .violation())
                .isEmpty();
    }

    @Test
    void dailyCountAndAmountShareOneDayCounterAndWeeklyCountsPerTarget() {
        LimitCheck.Plan plan = LimitCheck.plan(
                spec(),
                Map.of(
                        "perDay",
                        new BigDecimal("2"),
                        "perDayAmount",
                        new BigDecimal("50"),
                        "perProductPerWeek",
                        BigDecimal.ONE),
                usage("12.5", "0"),
                THURSDAY);
        assertThat(plan.violation()).isEmpty();
        assertThat(plan.reservations()).hasSize(2);
        LimitCheck.Reservation day = plan.reservations().getFirst();
        assertThat(day.scopeKey()).isEmpty();
        assertThat(day.window()).isEqualTo(LimitCheck.WINDOW_DAY);
        assertThat(day.windowStart()).isEqualTo(THURSDAY);
        assertThat(day.maxCount()).isEqualTo(2);
        assertThat(day.maxAmount()).isEqualByComparingTo("50");
        assertThat(day.amount()).isEqualByComparingTo("12.5");
        LimitCheck.Reservation week = plan.reservations().get(1);
        assertThat(week.scopeKey()).isEqualTo("product:7");
        assertThat(week.window()).isEqualTo(LimitCheck.WINDOW_WEEK);
        assertThat(week.windowStart()).isEqualTo(LocalDate.of(2026, 11, 16));
        assertThat(week.maxCount()).isEqualTo(1);
        assertThat(week.limitKey()).isEqualTo("perProductPerWeek");
    }

    @Test
    void amountOnlyDayLimitLeavesCountOpen() {
        LimitCheck.Reservation day = LimitCheck.plan(
                        spec(), Map.of("perDayAmount", BigDecimal.TEN), usage("1", "0"), THURSDAY)
                .reservations()
                .getFirst();
        assertThat(day.maxCount()).isNull();
        assertThat(day.limitKey()).isEqualTo("perDayAmount");
    }

    @Test
    void weekStartsOnMonday() {
        assertThat(LimitCheck.weekStart(LocalDate.of(2026, 11, 16))).isEqualTo(LocalDate.of(2026, 11, 16));
        assertThat(LimitCheck.weekStart(LocalDate.of(2026, 11, 22))).isEqualTo(LocalDate.of(2026, 11, 16));
    }

    @Test
    void policyLimitKeysMustBeDeclaredAndNonNegative() {
        assertThat(LimitCheck.invalidKey(spec(), Map.of("perDay", BigDecimal.ONE)))
                .isEmpty();
        assertThat(LimitCheck.invalidKey(spec(), Map.of("perHour", BigDecimal.ONE)))
                .contains("perHour");
        assertThat(LimitCheck.invalidKey(spec(), Map.of("perDay", new BigDecimal("-1"))))
                .contains("perDay");
    }

    /** AI1：同一对象按天、按月计数（跟价每个商品每天一次；补发退款每个买家每月一次）。 */
    @Test
    void perTargetDailyAndMonthlyCountsUseTheirOwnWindows() {
        Map<String, LimitKind> keys = new LinkedHashMap<>();
        keys.put("perOfferPerDay", LimitKind.COUNT_PER_TARGET_PER_DAY);
        keys.put("perBuyerPerMonth", LimitKind.COUNT_PER_TARGET_PER_MONTH);
        LimitCheck.Plan plan = LimitCheck.plan(
                new LimitSpec(keys),
                Map.of("perOfferPerDay", BigDecimal.ONE, "perBuyerPerMonth", BigDecimal.ONE),
                new DryRunResult("offer:7", "s", Map.of(), BigDecimal.ZERO, BigDecimal.ZERO),
                THURSDAY);
        assertThat(plan.violation()).isEmpty();
        assertThat(plan.reservations()).hasSize(2);
        LimitCheck.Reservation day = plan.reservations().get(0);
        assertThat(day.scopeKey()).isEqualTo("offer:7");
        assertThat(day.window()).isEqualTo(LimitCheck.WINDOW_DAY);
        assertThat(day.windowStart()).isEqualTo(THURSDAY);
        assertThat(day.maxCount()).isEqualTo(1);
        LimitCheck.Reservation month = plan.reservations().get(1);
        assertThat(month.window()).isEqualTo(LimitCheck.WINDOW_MONTH);
        assertThat(month.windowStart()).isEqualTo(THURSDAY.withDayOfMonth(1));
        assertThat(month.limitKey()).isEqualTo("perBuyerPerMonth");
    }
}
