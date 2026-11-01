package com.yuanyuan.common.testing;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * 可拨动的时钟：截止时间、超时扫描、冷静期等用例（专题“超时与定时任务”）用它推进时间，不 sleep。
 * 业务代码注入 {@link Clock}，测试注入本类。
 */
public final class MutableClock extends Clock {

    private volatile Instant now;
    private final ZoneId zone;

    public MutableClock(Instant start) {
        this(start, ZoneOffset.UTC);
    }

    private MutableClock(Instant start, ZoneId zone) {
        this.now = start;
        this.zone = zone;
    }

    /** 2026-11-09T00:00:00Z，迭代 1 开始日。 */
    public static MutableClock startingAtDefault() {
        return new MutableClock(Instant.parse("2026-11-09T00:00:00Z"));
    }

    public MutableClock advance(Duration d) {
        now = now.plus(d);
        return this;
    }

    public MutableClock set(Instant instant) {
        now = instant;
        return this;
    }

    @Override
    public Instant instant() {
        return now;
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId z) {
        return new MutableClock(now, z);
    }
}
