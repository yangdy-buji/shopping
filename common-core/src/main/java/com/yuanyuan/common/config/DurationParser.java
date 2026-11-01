package com.yuanyuan.common.config;

import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析 sys_config 中的时长值，不依赖 Spring。支持两种写法：
 * 简写 {@code 500ms}、{@code 30s}、{@code 15m}、{@code 2h}、{@code 7d}（无单位按毫秒，与 Spring DurationStyle.SIMPLE 一致），
 * 以及 ISO-8601 {@code PT15M}、{@code P7D}。
 */
final class DurationParser {
    private static final Pattern SIMPLE = Pattern.compile("^([+-]?\\d+)(ns|us|ms|s|m|h|d)?$");

    private DurationParser() {}

    static Duration parse(String value) {
        String v = value.trim();
        Matcher m = SIMPLE.matcher(v.toLowerCase(Locale.ROOT));
        if (m.matches()) {
            long amount = Long.parseLong(m.group(1));
            String unit = m.group(2) == null ? "ms" : m.group(2);
            return switch (unit) {
                case "ns" -> Duration.ofNanos(amount);
                case "us" -> Duration.ofNanos(Math.multiplyExact(amount, 1000L));
                case "ms" -> Duration.ofMillis(amount);
                case "s" -> Duration.ofSeconds(amount);
                case "m" -> Duration.ofMinutes(amount);
                case "h" -> Duration.ofHours(amount);
                case "d" -> Duration.ofDays(amount);
                default -> throw new IllegalStateException(unit);
            };
        }
        try {
            return Duration.parse(v.toUpperCase(Locale.ROOT));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("Invalid duration '" + value + "'", e);
        }
    }
}
