package com.yuanyuan.app;

import com.yuanyuan.common.event.ListenerConcurrencyLimit;
import com.yuanyuan.common.event.ListenerExecutors;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.scheduling.annotation.AsyncConfigurer;

/**
 * {@code @ApplicationModuleListener}（@Async）的执行器：每个任务一个虚拟线程，加并发上限（变更 iteration-5 #454）。
 * 仍用 SimpleAsyncTaskExecutor：OTel Agent 按这个类传递链路上下文，事件监听器的 traceId 不断。
 * 上限 {@code shop.events.listener-concurrency}（EVENT_LISTENER_CONCURRENCY），0 表示连接池的一半（至少 2）：留一半连接给请求线程与定时任务。
 *
 * <p>慢监听器（同步调模型，见 {@link ListenerExecutors}）走第二个执行器，上限 {@code shop.events.slow-listener-concurrency}
 * （EVENT_SLOW_LISTENER_CONCURRENCY），0 表示缺省通道上限的三分之一（至少 1）；两条通道互不占额度（变更 iteration-5 #817）。
 *
 * <p>优雅停机（review 2026-12-21 S4）：{@link ListenerShutdown} 在 HTTP 排空、Web 服务器停止之后、连接池关闭之前，让两条通道排队的监听器不再开跑，
 * 并等在跑的结束，两条通道共用 {@code shop.events.shutdown-await}（缺省 10 秒；compose 的 stop_grace_period 45 秒 = HTTP 排空最多 30 秒 + 这里）。
 * 没跑的与超时没跑完的登记留在库里，由过期检查（spring.modulith.events.staleness）转 FAILED 后 worker 补投。
 */
@Configuration(proxyBeanMethods = false)
class EventListenerExecutionConfiguration implements AsyncConfigurer {

    private final int configured;
    private final int slowConfigured;
    private final int poolSize;
    private final ObjectProvider<MeterRegistry> meters;
    private final ListenerShutdown shutdown;

    EventListenerExecutionConfiguration(
            @Value("${shop.events.listener-concurrency:0}") int configured,
            @Value("${shop.events.slow-listener-concurrency:0}") int slowConfigured,
            @Value("${spring.datasource.hikari.maximum-pool-size:20}") int poolSize,
            @Value("${shop.events.shutdown-await:PT10S}") Duration shutdownAwait,
            ObjectProvider<MeterRegistry> meters) {
        this.configured = configured;
        this.slowConfigured = slowConfigured;
        this.poolSize = poolSize;
        this.meters = meters;
        this.shutdown = new ListenerShutdown(shutdownAwait);
    }

    /** 停机时等两条通道的监听器（与下面两个执行器的并发上限是同一批对象）。 */
    @Bean
    ListenerShutdown eventListenerShutdown() {
        return shutdown;
    }

    static int limit(int configured, int poolSize) {
        return configured > 0 ? configured : Math.max(2, poolSize / 2);
    }

    static int slowLimit(int configured, int generalLimit) {
        return configured > 0 ? configured : Math.max(1, generalLimit / 3);
    }

    /** 慢监听器通道：监听器方法上写 {@code @Async(ListenerExecutors.SLOW)} 才会用到。 */
    @Bean(ListenerExecutors.SLOW)
    Executor slowEventListenerExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("slow-event-listener-");
        executor.setVirtualThreads(true);
        executor.setTaskDecorator(shutdown.track(new ListenerConcurrencyLimit(
                slowLimit(slowConfigured, limit(configured, poolSize)),
                meters.getIfAvailable(),
                "shop.event.listener.slow")));
        return executor;
    }

    @Override
    public Executor getAsyncExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("event-listener-");
        executor.setVirtualThreads(true);
        executor.setTaskDecorator(
                shutdown.track(new ListenerConcurrencyLimit(limit(configured, poolSize), meters.getIfAvailable())));
        return executor;
    }

    /**
     * 停机：阶段排在 Web 服务器停止（{@link WebServerApplicationContext#START_STOP_LIFECYCLE_PHASE}）之后、单例销毁（连接池关闭）之前。
     * 先让所有通道停止开跑新任务，再在同一个期限内等在跑的结束。
     */
    static final class ListenerShutdown implements SmartLifecycle {

        static final int PHASE = WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE - 1024;
        private static final Logger log = LoggerFactory.getLogger(ListenerShutdown.class);

        private final Duration await;
        private final List<ListenerConcurrencyLimit> limits = new CopyOnWriteArrayList<>();
        private volatile boolean running;

        ListenerShutdown(Duration await) {
            this.await = await;
        }

        ListenerConcurrencyLimit track(ListenerConcurrencyLimit limit) {
            limits.add(limit);
            return limit;
        }

        @Override
        public void start() {
            running = true;
        }

        @Override
        public void stop() {
            running = false;
            limits.forEach(ListenerConcurrencyLimit::stopStarting);
            long deadline = System.nanoTime() + await.toNanos();
            try {
                for (ListenerConcurrencyLimit limit : limits) {
                    Duration left = Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
                    if (!limit.awaitIdle(left)) {
                        log.warn(
                                "event listeners still running after {}, exiting anyway (publications stay incomplete and"
                                        + " are resubmitted): {}",
                                await,
                                limit.active());
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        @Override
        public boolean isRunning() {
            return running;
        }

        @Override
        public int getPhase() {
            return PHASE;
        }
    }
}
