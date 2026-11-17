package com.yuanyuan.spi;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * 本次调用的截止时间（绝对时间，跨重试与多步协议不漂移）。
 *
 * @param at 截止时刻（UTC）
 */
public record Deadline(Instant at) {

    public Deadline {
        Objects.requireNonNull(at, "at");
    }

    public static Deadline at(Instant at) {
        return new Deadline(at);
    }

    /** 从现在起 {@code timeout} 之后。 */
    public static Deadline after(Clock clock, Duration timeout) {
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must not be negative");
        }
        return new Deadline(clock.instant().plus(timeout));
    }

    /** 剩余时间，已过期为 0。 */
    public Duration remaining(Clock clock) {
        Duration d = Duration.between(clock.instant(), at);
        return d.isNegative() ? Duration.ZERO : d;
    }

    public boolean isExpired(Clock clock) {
        return !clock.instant().isBefore(at);
    }
}
