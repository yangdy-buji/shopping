package com.yuanyuan.growth.domain;

import com.yuanyuan.common.site.SiteContext;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * 发布执行的纯函数（平台 SPI 计划 G3 步骤 4、5；引流页「配额与成本护栏」「幂等与重试」）。
 *
 * <ul>
 *   <li>退避：第 n 次失败后等 1 分钟 × 2^(n−1)，上限 1 小时；平台给了 retry-after 且更长时取它；
 *   <li>每日上限 = min(账号 daily_cap, 平台配额的一半)，按洛杉矶业务日计；
 *   <li>到上限的任务顺延到下一业务日的同一本地时刻（按洛杉矶时区加一天，夏令时切换日不是 24 小时）。
 * </ul>
 */
public final class PublishPolicy {

    public static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    static final Duration BASE = Duration.ofMinutes(1);
    static final Duration MAX = Duration.ofHours(1);

    private PublishPolicy() {}

    /** @param failures 含本次在内的失败次数（≥ 1） */
    public static Duration backoff(int failures, Duration retryAfter) {
        int n = Math.max(1, failures);
        Duration d = n > 7 ? MAX : BASE.multipliedBy(1L << (n - 1));
        if (d.compareTo(MAX) > 0) {
            d = MAX;
        }
        if (retryAfter != null && retryAfter.compareTo(d) > 0) {
            d = retryAfter.compareTo(MAX) > 0 ? MAX : retryAfter;
        }
        return d;
    }

    /** @param platformHalf 平台配额的一半（{@code DailyCap.half()}；没有公开配额为 {@link Integer#MAX_VALUE}） */
    public static int dailyCap(int accountCap, int platformHalf) {
        return Math.max(0, Math.min(accountCap, platformHalf));
    }

    /** {@code at} 所在洛杉矶业务日的 [开始, 结束)（UTC 时刻）。 */
    public static Instant[] businessDay(Instant at) {
        LocalDate d = at.atZone(BUSINESS_ZONE).toLocalDate();
        return new Instant[] {
            d.atStartOfDay(BUSINESS_ZONE).toInstant(),
            d.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant()
        };
    }

    public static LocalDate businessDate(Instant at) {
        return at.atZone(BUSINESS_ZONE).toLocalDate();
    }

    /**
     * 顺延到下一业务日：原到期时间的本地时刻放到 {@code now} 所在业务日的下一天；原时刻落在夏令时缺口时按时区规则前移。
     */
    public static Instant nextBusinessDaySameTime(Instant due, Instant now) {
        ZonedDateTime local = due.atZone(BUSINESS_ZONE);
        LocalDate next = businessDate(now).plusDays(1);
        return ZonedDateTime.of(next, local.toLocalTime(), BUSINESS_ZONE).toInstant();
    }
}
