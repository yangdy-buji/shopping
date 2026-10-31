package com.yuanyuan.common.job;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 定时任务心跳（“非功能与安全基线”§5）：任务成功后调用 {@link #success(String)}，
 * 上报 {@code deadline_scan_last_success_seconds{job}}（最近一次成功的 epoch 秒），超过 3 个周期未更新告警（P2）。
 */
public class JobHeartbeat {

    public static final String METRIC = "deadline_scan_last_success_seconds";

    private final MeterRegistry registry;
    private final Clock clock;
    private final ConcurrentHashMap<String, AtomicLong> lastSuccess = new ConcurrentHashMap<>();

    public JobHeartbeat(MeterRegistry registry) {
        this(registry, Clock.systemUTC());
    }

    JobHeartbeat(MeterRegistry registry, Clock clock) {
        this.registry = registry;
        this.clock = clock;
    }

    public void success(String job) {
        lastSuccess
                .computeIfAbsent(job, j -> {
                    AtomicLong holder = new AtomicLong();
                    Gauge.builder(METRIC, holder, AtomicLong::get)
                            .tag("job", j)
                            .description("Epoch seconds of the last successful run")
                            .register(registry);
                    return holder;
                })
                .set(clock.instant().getEpochSecond());
    }
}
