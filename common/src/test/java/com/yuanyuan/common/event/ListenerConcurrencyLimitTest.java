package com.yuanyuan.common.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SimpleAsyncTaskExecutor;

class ListenerConcurrencyLimitTest {

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    SimpleAsyncTaskExecutor executor(ListenerConcurrencyLimit limit) {
        SimpleAsyncTaskExecutor e = new SimpleAsyncTaskExecutor("test-listener-");
        e.setVirtualThreads(true);
        e.setTaskDecorator(limit);
        return e;
    }

    /** 不反压：所有名额被占住时，提交方照样立刻返回；放开后全部跑完，同时运行数不超过上限。 */
    @Test
    void submitterNeverBlocksAndConcurrencyIsCapped() throws Exception {
        ListenerConcurrencyLimit limit = new ListenerConcurrencyLimit(3, meters);
        SimpleAsyncTaskExecutor executor = executor(limit);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(200);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();

        long start = System.nanoTime();
        for (int i = 0; i < 200; i++) {
            executor.execute(() -> {
                peak.accumulateAndGet(running.incrementAndGet(), Math::max);
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    running.decrementAndGet();
                    done.countDown();
                }
            });
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));

        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (limit.active() < 3 && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertThat(limit.active()).isEqualTo(3);
        deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (limit.waiting() < 197 && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertThat(limit.waiting()).isEqualTo(197);
        assertThat(meters.get("shop.event.listener.waiting").gauge().value()).isEqualTo(197d);
        assertThat(meters.get("shop.event.listener.active").gauge().value()).isEqualTo(3d);

        release.countDown();
        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(peak.get()).isLessThanOrEqualTo(3);
    }

    @Test
    void failedTaskReleasesItsPermit() throws Exception {
        ListenerConcurrencyLimit limit = new ListenerConcurrencyLimit(1, null);
        assertThatThrownBy(() -> limit.decorate(() -> {
                            throw new IllegalStateException("listener failed");
                        })
                        .run())
                .isInstanceOf(IllegalStateException.class);
        AtomicInteger ran = new AtomicInteger();
        limit.decorate(ran::incrementAndGet).run();
        assertThat(ran).hasValue(1);
        assertThat(limit.active()).isZero();
    }

    @Test
    void interruptedWhileQueuedDoesNotRunTheTask() {
        ListenerConcurrencyLimit limit = new ListenerConcurrencyLimit(1, null);
        AtomicInteger ran = new AtomicInteger();
        Thread.currentThread().interrupt();
        limit.decorate(ran::incrementAndGet).run();
        assertThat(Thread.interrupted()).isTrue();
        assertThat(ran).hasValue(0);
        assertThat(limit.waiting()).isZero();
    }

    @Test
    void limitMustBePositive() {
        assertThatThrownBy(() -> new ListenerConcurrencyLimit(0, null)).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 优雅停机（review 2026-12-21 S4）：stopStarting 之后排队的任务不再开跑（登记留在 PUBLISHED，由过期检查转 FAILED 后补投），
     * 已在跑的跑完；awaitIdle 等到在跑的结束才返回，超时返回 false。
     */
    @Test
    void stopStartingLetsRunningTasksFinishAndDropsQueuedOnes() throws Exception {
        ListenerConcurrencyLimit limit = new ListenerConcurrencyLimit(1, null);
        SimpleAsyncTaskExecutor executor = executor(limit);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger finished = new AtomicInteger();
        AtomicInteger queuedRan = new AtomicInteger();
        executor.execute(() -> {
            started.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            finished.incrementAndGet();
        });
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        executor.execute(queuedRan::incrementAndGet);
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (limit.waiting() < 1 && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }

        limit.stopStarting();
        assertThat(limit.awaitIdle(Duration.ofMillis(100))).isFalse();
        Thread.ofVirtual().start(() -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            release.countDown();
        });
        assertThat(limit.awaitIdle(Duration.ofSeconds(5))).isTrue();
        assertThat(finished).hasValue(1);

        // 排队的那个拿到名额后看到停止标志直接返回；停止后新提交的也不跑
        executor.execute(queuedRan::incrementAndGet);
        Thread.sleep(200);
        assertThat(queuedRan).hasValue(0);
        assertThat(limit.active()).isZero();
        assertThat(limit.waiting()).isZero();

        // 恢复后新提交的照常跑
        limit.resumeStarting();
        CountDownLatch resumed = new CountDownLatch(1);
        executor.execute(resumed::countDown);
        assertThat(resumed.await(5, TimeUnit.SECONDS)).isTrue();
    }
}
