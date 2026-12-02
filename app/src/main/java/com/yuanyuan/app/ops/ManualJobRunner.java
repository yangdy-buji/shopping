package com.yuanyuan.app.ops;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.config.api.JobOpsApi;
import jakarta.annotation.PreDestroy;
import java.lang.reflect.InvocationTargetException;
import java.time.Clock;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.LockingTaskExecutor;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 手动执行（管理后台 #16，变更 iteration-5 #240）：worker 每 10 秒取 PENDING，条件更新认领后在独立线程执行（不占调度线程池）。
 * 用与调度相同的锁名：锁被占用（调度正在跑或另一实例在跑）记 SKIPPED，不排队也不并发。经代理调用，方法上的 ShedLock 拦截器见到
 * 本线程已持锁直接放行，运行结果拦截器照常回写大盘。
 */
@Component
@Profile("worker")
class ManualJobRunner {

    private static final Logger log = LoggerFactory.getLogger(ManualJobRunner.class);
    private static final ThreadLocal<Boolean> MANUAL = new ThreadLocal<>();
    private static final int CONCURRENCY = 2;
    static final Duration DEFAULT_LOCK = Duration.ofMinutes(10);
    static final String PURGE_JOB = "system.job-run-purge";
    /** 运行记录保留天数（设计未规定；与风控判定记录同为 90 天）。 */
    static final Duration RETENTION = Duration.ofDays(90);

    private final JobOpsApi jobs;
    private final JobCatalog catalog;
    private final LockingTaskExecutor locking;
    private final Environment env;
    private final Clock clock;
    private final JobHeartbeat heartbeat;
    private final ExecutorService pool = Executors.newFixedThreadPool(CONCURRENCY);
    private final Semaphore slots = new Semaphore(CONCURRENCY);

    ManualJobRunner(
            JobOpsApi jobs,
            JobCatalog catalog,
            LockProvider locks,
            Environment env,
            Clock clock,
            JobHeartbeat heartbeat) {
        this.jobs = jobs;
        this.catalog = catalog;
        this.locking = new DefaultLockingTaskExecutor(locks);
        this.env = env;
        this.clock = clock;
        this.heartbeat = heartbeat;
    }

    static boolean isManual() {
        return Boolean.TRUE.equals(MANUAL.get());
    }

    /** 轮询间隔可配（缺省 10 秒、首次 15 秒）；集成测试调短以免每次手动执行空等（门禁提速，platform-spi #98）。 */
    @Scheduled(
            fixedDelayString = "${shop.ops.manual-job-poll.interval:PT10S}",
            initialDelayString = "${shop.ops.manual-job-poll.initial-delay:PT15S}")
    public void poll() {
        jobs.expireStaleRuns();
        int free = slots.availablePermits();
        if (free == 0) {
            return;
        }
        for (JobOpsApi.PendingJobRun run : jobs.pendingRuns(free)) {
            if (!slots.tryAcquire()) {
                return;
            }
            if (!jobs.claimRun(run.id())) {
                slots.release();
                continue;
            }
            pool.execute(() -> {
                try {
                    execute(run);
                } finally {
                    slots.release();
                }
            });
        }
    }

    @Scheduled(cron = "0 37 4 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = PURGE_JOB, lockAtMostFor = "PT30M")
    public void purge() {
        while (jobs.purgeRuns(clock.instant().minus(RETENTION)) > 0) {
            // 每批有上限，删完为止
        }
        heartbeat.success(PURGE_JOB);
    }

    /** 已认领的一次手动执行：结果写回 job_run。 */
    void execute(JobOpsApi.PendingJobRun run) {
        Outcome outcome;
        MANUAL.set(true);
        try {
            outcome = invoke(run.job());
        } finally {
            MANUAL.remove();
        }
        jobs.finishRun(run.id(), outcome.status(), outcome.error());
    }

    private record Outcome(String status, String error) {}

    private Outcome invoke(String job) {
        JobCatalog.Entry entry = catalog.find(job);
        if (entry == null) {
            // 滚动发布时可能认领到新版本才有的任务
            return new Outcome("FAILED", "JOB_NOT_ON_THIS_WORKER");
        }
        LockConfiguration config = new LockConfiguration(clock.instant(), job, lockAtMost(entry), Duration.ZERO);
        try {
            LockingTaskExecutor.TaskResult<Boolean> result = locking.executeWithLock(
                    () -> {
                        entry.invoke();
                        return Boolean.TRUE;
                    },
                    config);
            return result.wasExecuted() ? new Outcome("SUCCEEDED", null) : new Outcome("SKIPPED", "LOCK_HELD");
        } catch (Throwable t) {
            Throwable cause = t instanceof InvocationTargetException && t.getCause() != null ? t.getCause() : t;
            log.error(
                    "manual job failed: job={}, cause={}", job, cause.getClass().getName());
            return new Outcome("FAILED", cause.getClass().getName());
        }
    }

    private Duration lockAtMost(JobCatalog.Entry entry) {
        String text = env.resolvePlaceholders(entry.lockAtMostFor()).trim();
        if (text.isEmpty()) {
            return DEFAULT_LOCK;
        }
        try {
            return Duration.parse(text);
        } catch (DateTimeParseException e) {
            return DEFAULT_LOCK;
        }
    }

    @PreDestroy
    void shutdown() {
        pool.shutdown();
    }
}
