package com.yuanyuan.common.job;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 定时任务心跳（“非功能与安全基线”§5）：任务成功后调用 {@link #success(String)}，
 * 上报 {@code deadline_scan_last_success_seconds{job}}（最近一次成功的 epoch 秒），超过 3 个周期未更新告警（P2）。
 *
 * <p>周期由 {@link #expect(String, Duration)} 登记（worker 启动时按 {@code @Scheduled} 自动登记，见 app 的
 * JobScheduleMetrics），上报 {@code deadline_scan_period_seconds{job}} 与 {@code deadline_scan_tracking_since_seconds{job}}
 * （本进程开始跟踪的 epoch 秒）：告警按“最近成功时间（无则开始跟踪时间）距今超过 3 个周期”判定，重启后一直未成功的任务
 * 同样会在 3 个周期后告警（迭代 4 设计变更 #61）。
 */
public class JobHeartbeat {

    public static final String METRIC = "deadline_scan_last_success_seconds";
    public static final String PERIOD_METRIC = "deadline_scan_period_seconds";
    public static final String SINCE_METRIC = "deadline_scan_tracking_since_seconds";
    /** Prometheus 名 job_items_failed_total。 */
    public static final String ITEMS_FAILED_METRIC = "job.items.failed";

    private final MeterRegistry registry;
    private final Clock clock;
    private final ConcurrentHashMap<String, AtomicLong> lastSuccess = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> periods = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> trackingSince = new ConcurrentHashMap<>();

    public JobHeartbeat(MeterRegistry registry) {
        this(registry, Clock.systemUTC());
    }

    JobHeartbeat(MeterRegistry registry, Clock clock) {
        this.registry = registry;
        this.clock = clock;
    }

    /**
     * 任务结束上报。本轮有逐条失败时累加失败项指标；有候选且全部失败时不算成功，抛 {@link JobItemsFailedException}（见 {@link JobRound}）。
     *
     * @throws JobItemsFailedException 本轮有候选且全部失败
     */
    public void success(String job) {
        JobRound.Counts round = JobRound.take();
        if (round != null && round.failed() > 0) {
            registry.counter(ITEMS_FAILED_METRIC, "job", job).increment(round.failed());
            if (round.allFailed()) {
                throw new JobItemsFailedException(job, round.failed());
            }
        }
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

    /**
     * 登记任务的调度周期（重复登记以最后一次为准；开始跟踪时间只在首次登记时记录）。
     *
     * @param period 相邻两次调度的最大间隔；为空或非正值时忽略
     */
    public void expect(String job, Duration period) {
        if (period == null || period.isZero() || period.isNegative()) {
            return;
        }
        periods.computeIfAbsent(job, j -> {
                    // 先把失败项计数注册成 0：Prometheus 的 increase 要两个样本，否则第一轮失败看不出增加
                    registry.counter(ITEMS_FAILED_METRIC, "job", j);
                    // Gauge 只弱引用被观测对象：必须由本类强引用，否则 GC 后指标变成 NaN
                    AtomicLong since = trackingSince.computeIfAbsent(
                            j, k -> new AtomicLong(clock.instant().getEpochSecond()));
                    Gauge.builder(SINCE_METRIC, since, AtomicLong::get)
                            .tag("job", j)
                            .description("Epoch seconds since the job has been tracked by this process")
                            .register(registry);
                    AtomicLong holder = new AtomicLong();
                    Gauge.builder(PERIOD_METRIC, holder, AtomicLong::get)
                            .tag("job", j)
                            .description("Longest interval between two scheduled runs, in seconds")
                            .register(registry);
                    return holder;
                })
                .set(period.toSeconds());
    }

    /** 已登记周期的任务数（诊断与测试用）。 */
    public int expectedJobs() {
        return periods.size();
    }
}
