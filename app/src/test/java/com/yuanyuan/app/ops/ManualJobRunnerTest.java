package com.yuanyuan.app.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.config.api.JobOpsApi;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.javacrumbs.shedlock.core.LockConfiguration;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.core.SimpleLock;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * 手动执行与运行回写（变更 iteration-5 #240、#241）：真实的 ShedLock 代理 + 记录拦截器（只替换锁存储与 JobOpsApi），守住三件事：
 * 没拿到锁的调度不记录（拦截器顺序）；手动执行与调度同锁、锁被占用记 SKIPPED；手动执行经代理时不会被方法上的 ShedLock 再拦一次。
 */
class ManualJobRunnerTest {

    /** 进程内锁存储：locked 中的锁名拿不到。 */
    static class MemoryLocks implements LockProvider {
        final Set<String> locked = new HashSet<>();
        final List<String> acquired = new ArrayList<>();

        @Override
        public Optional<SimpleLock> lock(LockConfiguration config) {
            if (!locked.add(config.getName())) {
                return Optional.empty();
            }
            acquired.add(config.getName());
            return Optional.of(() -> locked.remove(config.getName()));
        }
    }

    public static class SampleJob {
        // 静态：测试拿到的是 CGLIB 代理，实例字段读不到目标对象的值
        static int runs;
        static RuntimeException fail;
        static boolean allItemsFail;

        @Scheduled(cron = "0 0 * * * *")
        @SchedulerLock(name = "sample.job", lockAtMostFor = "PT5M")
        public void run() {
            runs++;
            if (fail != null) {
                throw fail;
            }
            if (allItemsFail) {
                com.yuanyuan.common.job.JobRound.item();
                com.yuanyuan.common.job.JobRound.itemFailed();
                new com.yuanyuan.common.job.JobHeartbeat(new io.micrometer.core.instrument.simple.SimpleMeterRegistry())
                        .success("sample.job");
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableSchedulerLock(defaultLockAtMostFor = "PT10M", order = Ordered.LOWEST_PRECEDENCE - 10)
    @org.springframework.context.annotation.Import(JobRunAdvisorConfiguration.class)
    static class Config {
        @Bean
        MemoryLocks locks() {
            return new MemoryLocks();
        }

        @Bean
        JobOpsApi jobOps() {
            return mock(JobOpsApi.class);
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        public SampleJob sampleJob() {
            return new SampleJob();
        }

        @Bean
        JobHeartbeat heartbeat() {
            return new JobHeartbeat(new SimpleMeterRegistry());
        }

        @Bean
        JobCatalog catalog(
                org.springframework.beans.factory.config.ConfigurableListableBeanFactory beans,
                org.springframework.core.env.Environment env,
                JobOpsApi jobs) {
            return new JobCatalog(beans, env, jobs);
        }

        @Bean
        ManualJobRunner runner(
                JobOpsApi jobs,
                JobCatalog catalog,
                LockProvider locks,
                org.springframework.core.env.Environment env,
                Clock clock,
                JobHeartbeat heartbeat) {
            return new ManualJobRunner(jobs, catalog, locks, env, clock, heartbeat);
        }
    }

    private AnnotationConfigApplicationContext ctx;
    private JobOpsApi jobs;
    private SampleJob job;
    private MemoryLocks locks;
    private ManualJobRunner runner;

    @BeforeEach
    void start() {
        SampleJob.runs = 0;
        SampleJob.fail = null;
        ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().setActiveProfiles("worker");
        ctx.register(Config.class);
        ctx.refresh();
        jobs = ctx.getBean(JobOpsApi.class);
        job = ctx.getBean(SampleJob.class);
        locks = ctx.getBean(MemoryLocks.class);
        runner = ctx.getBean(ManualJobRunner.class);
        ctx.getBean(JobCatalog.class).register();
    }

    @AfterEach
    void stop() {
        ctx.close();
    }

    private static final String JOB = "sample.job";

    @Test
    void catalogRegistersScheduledLockedJobsWithoutManualUnlessAllowlisted() {
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<JobOpsApi.JobRegistration>> regs = ArgumentCaptor.forClass(List.class);
        verify(jobs).register(regs.capture());
        assertThat(regs.getValue()).extracting(JobOpsApi.JobRegistration::job).contains(JOB);
        JobOpsApi.JobRegistration sample = regs.getValue().stream()
                .filter(r -> r.job().equals(JOB))
                .findFirst()
                .orElseThrow();
        assertThat(sample.manualAllowed()).isFalse();
        assertThat(sample.periodSeconds()).isEqualTo(3600);
        // 不可逆的留存清理与事件补投不进白名单
        assertThat(JobCatalog.MANUAL_ALLOWED)
                .doesNotContain(
                        "user.privacy-retention",
                        "cs.retention-anonymize",
                        "notification.retention-purge",
                        "events.resubmit-incomplete",
                        "events.purge-completed");
    }

    @Test
    void scheduledRunIsRecordedWithLockHeldByItself() {
        job.run();

        assertThat(SampleJob.runs).isEqualTo(1);
        ArgumentCaptor<JobOpsApi.JobFinished> finished = ArgumentCaptor.forClass(JobOpsApi.JobFinished.class);
        verify(jobs).recordFinished(finished.capture());
        assertThat(finished.getValue().job()).isEqualTo(JOB);
        assertThat(finished.getValue().succeeded()).isTrue();
        assertThat(finished.getValue().manual()).isFalse();
        assertThat(locks.locked).isEmpty();
    }

    @Test
    void scheduledRunThatDidNotGetTheLockIsNotRecorded() {
        locks.locked.add(JOB);

        job.run();

        assertThat(SampleJob.runs).isZero();
        verify(jobs, never()).recordFinished(any());
    }

    /** 变更 iteration-5 #327：逐条吞异常的任务，本轮全部失败时记 FAILED（真实 ShedLock 代理 + 拦截器开启本轮）。 */
    @Test
    void allItemsFailedIsRecordedAsFailedThroughTheAdvisor() {
        SampleJob.allItemsFail = true;
        try {
            job.run();
        } catch (com.yuanyuan.common.job.JobItemsFailedException expected) {
            // 抛给调度器
        } finally {
            SampleJob.allItemsFail = false;
        }
        ArgumentCaptor<JobOpsApi.JobFinished> finished = ArgumentCaptor.forClass(JobOpsApi.JobFinished.class);
        verify(jobs).recordFinished(finished.capture());
        assertThat(finished.getValue().succeeded()).isFalse();
        assertThat(finished.getValue().error())
                .isEqualTo(com.yuanyuan.common.job.JobItemsFailedException.class.getName());
    }

    @Test
    void failedScheduledRunRecordsOnlyTheExceptionClass() {
        SampleJob.fail = new IllegalStateException("buyer@example.com");

        try {
            job.run();
        } catch (IllegalStateException expected) {
            // 任务异常继续抛给调度器
        }

        ArgumentCaptor<JobOpsApi.JobFinished> finished = ArgumentCaptor.forClass(JobOpsApi.JobFinished.class);
        verify(jobs).recordFinished(finished.capture());
        assertThat(finished.getValue().succeeded()).isFalse();
        assertThat(finished.getValue().error()).isEqualTo(IllegalStateException.class.getName());
    }

    @Test
    void manualRunExecutesOnceUnderTheSameLockAndIsMarkedManual() {
        runner.execute(new JobOpsApi.PendingJobRun(1L, JOB));

        assertThat(SampleJob.runs).isEqualTo(1);
        // 外层拿锁一次，方法上的 ShedLock 见到本线程已持锁不再取
        assertThat(locks.acquired).containsExactly(JOB);
        assertThat(locks.locked).isEmpty();
        verify(jobs).finishRun(eq(1L), eq("SUCCEEDED"), isNull());
        ArgumentCaptor<JobOpsApi.JobFinished> finished = ArgumentCaptor.forClass(JobOpsApi.JobFinished.class);
        verify(jobs).recordFinished(finished.capture());
        assertThat(finished.getValue().manual()).isTrue();
        assertThat(ManualJobRunner.isManual()).isFalse();
    }

    @Test
    void manualRunIsSkippedWhileTheJobIsRunning() {
        locks.locked.add(JOB);

        runner.execute(new JobOpsApi.PendingJobRun(2L, JOB));

        assertThat(SampleJob.runs).isZero();
        verify(jobs).finishRun(2L, "SKIPPED", "LOCK_HELD");
        verify(jobs, never()).recordFinished(any());
    }

    @Test
    void manualRunFailureIsWrittenBackWithTheRootCauseClass() {
        SampleJob.fail = new IllegalStateException("buyer@example.com");

        runner.execute(new JobOpsApi.PendingJobRun(3L, JOB));

        verify(jobs).finishRun(3L, "FAILED", IllegalStateException.class.getName());
        assertThat(locks.locked).isEmpty();
    }

    @Test
    void unknownJobOnThisWorkerFailsWithoutLocking() {
        runner.execute(new JobOpsApi.PendingJobRun(4L, "gone.job"));

        verify(jobs).finishRun(4L, "FAILED", "JOB_NOT_ON_THIS_WORKER");
        assertThat(locks.acquired).isEmpty();
    }
}
