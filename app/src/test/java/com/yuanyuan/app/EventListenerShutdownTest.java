package com.yuanyuan.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.app.EventListenerExecutionConfiguration.ListenerShutdown;
import com.yuanyuan.common.event.ListenerConcurrencyLimit;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;

/**
 * 事件监听器优雅停机（review 2026-12-21 S4）：停机阶段在 Web 服务器停止之后；停机时缺省通道跑完排队的、慢通道排队的不再开跑，
 * 等在跑的监听器跑完；两条通道共用一个期限，卡住的不会让停机超过期限（compose stop_grace_period 45 秒内要退出）。
 */
class EventListenerShutdownTest {

    /** 测试用异步方法：先占住缺省通道唯一的名额，第二个排队。 */
    static class Work {
        static final AtomicInteger done = new AtomicInteger();
        static final CountDownLatch firstStarted = new CountDownLatch(1);

        @Async
        public void run(long millis) throws InterruptedException {
            firstStarted.countDown();
            Thread.sleep(millis);
            done.incrementAndGet();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    static class AsyncOn {
        @Bean
        Work work() {
            return new Work();
        }
    }

    /** 真实装配：经 @Async 的缺省通道，一个在跑、一个排队；关闭上下文时两个都跑完。 */
    @Test
    void closingTheContextRunsQueuedListenersOfTheDefaultLane() throws Exception {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        // 与 Spring Boot 相同的类型转换（@Value 的 Duration）
        ctx.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance());
        ctx.getEnvironment()
                .getSystemProperties()
                .putAll(Map.of("shop.events.listener-concurrency", "1", "shop.events.shutdown-await", "PT5S"));
        ctx.register(EventListenerExecutionConfiguration.class, AsyncOn.class);
        ctx.refresh();
        Work.done.set(0);
        Work work = ctx.getBean(Work.class);
        work.run(300);
        assertThat(Work.firstStarted.await(5, TimeUnit.SECONDS)).isTrue();
        work.run(100);
        ctx.close();
        assertThat(Work.done).hasValue(2);
    }

    @Test
    void slowLaneDoesNotStartQueuedTasksDuringShutdown() throws Exception {
        ListenerShutdown shutdown = new ListenerShutdown(Duration.ofSeconds(5));
        SimpleAsyncTaskExecutor slow = executor(shutdown.track(new ListenerConcurrencyLimit(1, null), false));
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean firstDone = new AtomicBoolean();
        AtomicBoolean queuedRan = new AtomicBoolean();
        slow.execute(() -> sleepThen(started, 300, firstDone));
        assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
        slow.execute(() -> queuedRan.set(true));
        Thread.sleep(50);
        shutdown.stop();
        Thread.sleep(100);
        assertThat(firstDone).isTrue();
        assertThat(queuedRan).isFalse();
    }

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
        SimpleAsyncTaskExecutor general = executor(shutdown.track(new ListenerConcurrencyLimit(2, null), true));
        SimpleAsyncTaskExecutor slow = executor(shutdown.track(new ListenerConcurrencyLimit(1, null), false));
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

    /**
     * 停止后再启动（Spring 测试框架会暂停不在用的缓存上下文，再用时重新启动；运维上也可能 stop / start 同一个上下文）：
     * 两条通道都要恢复开跑，否则之后的监听器全部被静默丢弃。
     */
    @Test
    void listenersRunAgainAfterTheLifecycleIsRestarted() throws Exception {
        ListenerShutdown shutdown = new ListenerShutdown(Duration.ofSeconds(1));
        SimpleAsyncTaskExecutor general = executor(shutdown.track(new ListenerConcurrencyLimit(2, null), true));
        SimpleAsyncTaskExecutor slow = executor(shutdown.track(new ListenerConcurrencyLimit(1, null), false));
        shutdown.start();
        shutdown.stop();

        shutdown.start();
        CountDownLatch ran = new CountDownLatch(2);
        general.execute(ran::countDown);
        slow.execute(ran::countDown);

        assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(shutdown.isRunning()).isTrue();
    }

    @Test
    void stuckListenersDoNotDelayShutdownBeyondTheSharedBudget() throws Exception {
        ListenerShutdown shutdown = new ListenerShutdown(Duration.ofMillis(500));
        SimpleAsyncTaskExecutor general = executor(shutdown.track(new ListenerConcurrencyLimit(1, null), true));
        SimpleAsyncTaskExecutor slow = executor(shutdown.track(new ListenerConcurrencyLimit(1, null), false));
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
