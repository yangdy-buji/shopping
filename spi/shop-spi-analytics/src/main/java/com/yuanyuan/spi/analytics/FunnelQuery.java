package com.yuanyuan.spi.analytics;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/**
 * 有序漏斗查询：同一个人（匿名 id 已按关联事件并到用户）在区间内依次完成各步才计入该步。
 *
 * @param steps 事件名，按漏斗顺序（2 到 {@link AnalyticsLimits#MAX_FUNNEL_STEPS} 步）
 * @param from 起始日（含）
 * @param to 结束日（含）
 * @param timezone 日期的时区（IANA 名，如 America/Los_Angeles；提供方不支持时按 UTC）
 */
public record FunnelQuery(List<String> steps, LocalDate from, LocalDate to, String timezone) {
    public FunnelQuery {
        steps = List.copyOf(Objects.requireNonNull(steps, "steps"));
        if (steps.size() < 2 || steps.size() > AnalyticsLimits.MAX_FUNNEL_STEPS) {
            throw new IllegalArgumentException("a funnel has 2.." + AnalyticsLimits.MAX_FUNNEL_STEPS + " steps");
        }
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from is after to");
        }
        timezone = timezone == null || timezone.isBlank() ? "UTC" : timezone;
    }
}
