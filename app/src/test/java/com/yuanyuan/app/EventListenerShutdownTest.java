package com.yuanyuan.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.app.EventListenerExecutionConfiguration.ListenerShutdown;
import com.yuanyuan.common.event.ListenerConcurrencyLimit;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.core.task.SimpleAsyncTaskExecutor;

/**
 * 事件监听器优雅停机（review 2026-12-21 S4）：停机阶段在 Web 服务器停止之后；停机时等在跑的监听器跑完，
 * 两条通道共用一个期限，卡住的不会让停机超过期限（compose stop_grace_period 45 秒内要退出）。
 */
class EventListenerShutdownTest {

    private static SimpleAsyncTaskExecutor executor(ListenerConcurrencyLimit limit) {
        SimpleAsyncTaskExecutor e = new SimpleAsyncTaskExecutor("test-listener-");
        e.setVirtualThreads(true);
        e.setTaskDecorator(limit);
        return e;
    }

    @Test
    void stopsAfterTheWebServerHasDrained() {
        assertThat(ListenerShutdown.PHASE)
                .isLessThan(WebServerApplicationContext.GRACEFUL_SHUTDOWN_PHASE)
                .isLessThan(WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE);
        ListenerShutdown shutdown = new ListenerShutdown(Duration.ofSeconds(1));
        assertThat(shutdown.getPhase()).isEqualTo(ListenerShutdown.PHASE);
        shutdown.start();
        assertThat(shutdown.isRunning()).isTrue();
    }

    @Test
    void stopWaitsForRunningListenersToFinish() throws Exception {
        ListenerShutdown shutdown = new ListenerShutdown(Duration.ofSeconds(5));
        SimpleAsyncTaskExecutor general = executor(shutdown.track(new ListenerConcurrencyLimit(2, null)));
        SimpleAsyncTaskExecutor slow = executor(shutdown.track(new ListenerConcurrencyLimit(1, null)));
        CountDownLatch started = new CountDownLatch(2);
        AtomicBoolean generalDone = new AtomicBoolean();
        AtomicBoolean slowDone = new AtomicBoolean();
        general.execute(() -> sleepThen(started, 300, generalDone));
        slow.execute(() -> sleepThen(started, 400, slowDone));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        shutdown.start();
        shutdown.stop();

        assertThat(generalDone).isTrue();
        assertThat(slowDone).isTrue();
        assertThat(shutdown.isRunning()).isFalse();
    }

    @Test
    void stuckListenersDoNotDelayShutdownBeyondTheSharedBudget() throws Exception {
        ListenerShutdown shutdown = new ListenerShutdown(Duration.ofMillis(500));
        SimpleAsyncTaskExecutor general = executor(shutdown.track(new ListenerConcurrencyLimit(1, null)));
        SimpleAsyncTaskExecutor slow = executor(shutdown.track(new ListenerConcurrencyLimit(1, null)));
        CountDownLatch started = new CountDownLatch(2);
        CountDownLatch never = new CountDownLatch(1);
        general.execute(() -> block(started, never));
        slow.execute(() -> block(started, never));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();

        long t0 = System.nanoTime();
        shutdown.stop();
        Duration took = Duration.ofNanos(System.nanoTime() - t0);
        assertThat(took).isGreaterThanOrEqualTo(Duration.ofMillis(450)).isLessThan(Duration.ofMillis(900));
        never.countDown();
    }

    private static void sleepThen(CountDownLatch started, long millis, AtomicBoolean done) {
        started.countDown();
        try {
            Thread.sleep(millis);
            done.set(true);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void block(CountDownLatch started, CountDownLatch never) {
        started.countDown();
        try {
            never.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
