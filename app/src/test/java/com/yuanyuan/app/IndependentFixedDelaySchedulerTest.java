package com.yuanyuan.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.support.CronTrigger;

/** 固定间隔任务互不阻塞，也不拖住 cron 任务的触发（全局 review 2026-12-19 R-01）。 */
class IndependentFixedDelaySchedulerTest {

    final IndependentFixedDelayScheduler scheduler = new IndependentFixedDelayScheduler();

    IndependentFixedDelaySchedulerTest() {
        scheduler.setVirtualThreads(true);
    }

    @AfterEach
    void close() {
        scheduler.close();
    }

    @Test
    void aSlowFixedDelayTaskDoesNotHoldUpOtherTasks() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch slowStarted = new CountDownLatch(1);
        scheduler.scheduleWithFixedDelay(
                () -> {
                    slowStarted.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                },
                Duration.ofMillis(10));
        assertThat(slowStarted.await(5, TimeUnit.SECONDS)).isTrue();

        CountDownLatch otherDelay = new CountDownLatch(3);
        CountDownLatch cron = new CountDownLatch(1);
        scheduler.scheduleWithFixedDelay(otherDelay::countDown, Duration.ofMillis(20));
        scheduler.schedule(cron::countDown, new CronTrigger("* * * * * *"));
        try {
            // 慢任务还卡着：另一个固定间隔任务照常一轮轮执行，cron 任务照常触发
            assertThat(otherDelay.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(cron.await(5, TimeUnit.SECONDS)).isTrue();
        } finally {
            release.countDown();
        }
    }

    @Test
    void keepsFixedDelaySemanticsNoOverlapAndSurvivesFailures() throws Exception {
        AtomicInteger running = new AtomicInteger();
        AtomicBoolean overlapped = new AtomicBoolean();
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch enough = new CountDownLatch(4);
        scheduler.setErrorHandler(t -> {});
        scheduler.scheduleWithFixedDelay(
                () -> {
                    if (running.incrementAndGet() > 1) {
                        overlapped.set(true);
                    }
                    try {
                        Thread.sleep(30);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        running.decrementAndGet();
                    }
                    enough.countDown();
                    if (runs.incrementAndGet() == 2) {
                        throw new IllegalStateException("boom"); // 失败不影响下一次
                    }
                },
                Duration.ofMillis(5));
        assertThat(enough.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(overlapped).isFalse();
    }

    @Test
    void cancelStopsFurtherRuns() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch first = new CountDownLatch(1);
        ScheduledFuture<?> f = scheduler.scheduleWithFixedDelay(
                () -> {
                    runs.incrementAndGet();
                    first.countDown();
                },
                Duration.ofMillis(10));
        assertThat(first.await(5, TimeUnit.SECONDS)).isTrue();
        f.cancel(false);
        assertThat(f.isCancelled()).isTrue();
        Thread.sleep(60); // 取消瞬间正在执行的那一次可以跑完
        int after = runs.get();
        Thread.sleep(150);
        assertThat(runs.get()).isEqualTo(after);
    }
}
