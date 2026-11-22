package com.yuanyuan.agent.domain;

import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 限额判定（平台 SPI 计划 N2 步骤 3）：单次类（单次金额、幅度）当场判定；计数类（每日次数与金额、每对象每周次数）转成计数器占用，由网关以条件更新原子累加，
 * 任一占用失败即超限。策略里没写的键不限；只认动作在 {@link LimitSpec} 里声明的键。
 */
public final class LimitCheck {

    public static final String WINDOW_DAY = "DAY";
    public static final String WINDOW_WEEK = "WEEK";
    public static final String WINDOW_MONTH = "MONTH";

    private LimitCheck() {}

    /**
     * 一次计数器占用：{@code (scopeKey, window, windowStart)} 这一行加 1 次、加 {@code amount}，加完不得超过上限（为空不限）。
     *
     * @param limitKey 触发超限时报告的限额键
     */
    public record Reservation(
            String scopeKey,
            String window,
            LocalDate windowStart,
            Integer maxCount,
            BigDecimal maxAmount,
            BigDecimal amount,
            String limitKey) {}

    /** @param violation 当场判定超限的限额键；没有为空 */
    public record Plan(Optional<String> violation, List<Reservation> reservations) {}

    /**
     * @param businessDay 洛杉矶业务日
     */
    public static Plan plan(LimitSpec spec, Map<String, BigDecimal> limits, DryRunResult usage, LocalDate businessDay) {
        Integer dayCount = null;
        BigDecimal dayAmount = null;
        String dayKey = null;
        List<Reservation> out = new ArrayList<>();
        for (Map.Entry<String, LimitKind> e : spec.keys().entrySet()) {
            BigDecimal limit = limits.get(e.getKey());
            if (limit == null) {
                continue;
            }
            switch (e.getValue()) {
                case AMOUNT_PER_CALL -> {
                    if (usage.amount().compareTo(limit) > 0) {
                        return new Plan(Optional.of(e.getKey()), List.of());
                    }
                }
                case MAGNITUDE_MAX -> {
                    if (usage.magnitude().abs().compareTo(limit) > 0) {
                        return new Plan(Optional.of(e.getKey()), List.of());
                    }
                }
                case COUNT_PER_DAY -> {
                    dayCount = limit.intValue();
                    dayKey = dayKey == null ? e.getKey() : dayKey;
                }
                case AMOUNT_PER_DAY -> {
                    dayAmount = limit;
                    dayKey = dayKey == null ? e.getKey() : dayKey;
                }
                case COUNT_PER_TARGET_PER_WEEK ->
                    out.add(new Reservation(
                            usage.target(),
                            WINDOW_WEEK,
                            weekStart(businessDay),
                            limit.intValue(),
                            null,
                            BigDecimal.ZERO,
                            e.getKey()));
                case COUNT_PER_TARGET_PER_DAY ->
                    out.add(new Reservation(
                            usage.target(),
                            WINDOW_DAY,
                            businessDay,
                            limit.intValue(),
                            null,
                            BigDecimal.ZERO,
                            e.getKey()));
                case COUNT_PER_TARGET_PER_MONTH ->
                    out.add(new Reservation(
                            usage.target(),
                            WINDOW_MONTH,
                            businessDay.withDayOfMonth(1),
                            limit.intValue(),
                            null,
                            BigDecimal.ZERO,
                            e.getKey()));
            }
        }
        if (dayKey != null) {
            out.addFirst(new Reservation("", WINDOW_DAY, businessDay, dayCount, dayAmount, usage.amount(), dayKey));
        }
        return new Plan(Optional.empty(), List.copyOf(out));
    }

    /** 业务周从周一开始。 */
    public static LocalDate weekStart(LocalDate day) {
        return day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    /** 限额 JSON 的键只能是动作声明的，值不得为负。返回第一个不合法的键。 */
    public static Optional<String> invalidKey(LimitSpec spec, Map<String, BigDecimal> limits) {
        for (Map.Entry<String, BigDecimal> e : limits.entrySet()) {
            if (!spec.keys().containsKey(e.getKey())
                    || e.getValue() == null
                    || e.getValue().signum() < 0) {
                return Optional.of(e.getKey());
            }
        }
        return Optional.empty();
    }
}
