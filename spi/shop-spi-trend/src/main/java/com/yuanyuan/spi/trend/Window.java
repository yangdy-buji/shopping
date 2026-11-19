package com.yuanyuan.spi.trend;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/** 时间窗口 [from, to)。 */
public record Window(Instant from, Instant to) {

    public Window {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("window from must be before to");
        }
    }

    /** 截至 {@code to} 的最近一段。 */
    public static Window ending(Instant to, Duration length) {
        return new Window(to.minus(length), to);
    }

    public Duration length() {
        return Duration.between(from, to);
    }
}
