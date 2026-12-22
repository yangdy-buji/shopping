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
 * <p>优雅停机（review 2026-12-21 S4）：{@link ListenerShutdown} 在 HTTP 排空、Web 服务器停止之后、连接池关闭之前，缺省通道先跑完排队的监听器、
 * 慢通道排队的不再开跑，再等在跑的结束，两条通道共用 {@code shop.events.shutdown-await}（缺省 10 秒；compose 的 stop_grace_period 45 秒 = HTTP 排空最多 30 秒 + 这里）。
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
        executor.setTaskDecorator(shutdown.track(
                new ListenerConcurrencyLimit(
                        slowLimit(slowConfigured, limit(configured, poolSize)),
                        meters.getIfAvailable(),
                        "shop.event.listener.slow"),
                false));
        return executor;
    }

    @Override
    public Executor getAsyncExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("event-listener-");
        executor.setVirtualThreads(true);
        executor.setTaskDecorator(shutdown.track(
                new ListenerConcurrencyLimit(limit(configured, poolSize), meters.getIfAvailable()), true));
        return executor;
    }

    /**
     * 停机：阶段排在 Web 服务器停止（{@link WebServerApplicationContext#START_STOP_LIFECYCLE_PHASE}）之后、单例销毁（连接池关闭）之前，
     * 在同一个期限（{@code shop.events.shutdown-await}）内：
     * <ol>
     *   <li>慢通道（同步调模型、税务等外部调用，单次可达数分钟）立即停止开跑排队的任务；
     *   <li>缺省通道继续跑完排队的任务（含在跑的监听器提交后派生的后续事件），连续两次看到“在跑 + 排队 = 0”才算排空；
     *   <li>到期或排空后所有通道停止开跑，再等在跑的结束（剩余时间）。
     * </ol>
     * 没跑的与超时没跑完的登记留在库里，由过期检查转 FAILED 后补投。
     */
    static final class ListenerShutdown implements SmartLifecycle {

        static final int PHASE = WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE - 1024;
        private static final Logger log = LoggerFactory.getLogger(ListenerShutdown.class);
        private static final long POLL_MILLIS = 20;

        private final Duration await;
        /** 停机时先排空排队任务的通道（缺省通道）。 */
        private final List<ListenerConcurrencyLimit> drained = new CopyOnWriteArrayList<>();
        /** 停机时立即停止开跑的通道（慢通道）。 */
        private final List<ListenerConcurrencyLimit> stoppedAtOnce = new CopyOnWriteArrayList<>();

        private volatile boolean running;

        ListenerShutdown(Duration await) {
            this.await = await;
        }

        /** @param drainQueued 停机时是否先跑完排队的任务（缺省通道 true，慢通道 false） */
        ListenerConcurrencyLimit track(ListenerConcurrencyLimit limit, boolean drainQueued) {
            (drainQueued ? drained : stoppedAtOnce).add(limit);
            return limit;
        }

        @Override
        public void start() {
            // 停止后再启动（测试框架暂停再启用缓存的上下文）：复位停止标志，否则监听器不再开跑
            allLimits().forEach(ListenerConcurrencyLimit::resumeStarting);
            running = true;
        }

        @Override
        public void stop() {
            running = false;
            long deadline = System.nanoTime() + await.toNanos();
            stoppedAtOnce.forEach(ListenerConcurrencyLimit::stopStarting);
            try {
                drainQueued(deadline);
                drained.forEach(ListenerConcurrencyLimit::stopStarting);
                for (ListenerConcurrencyLimit limit : allLimits()) {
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
                allLimits().forEach(ListenerConcurrencyLimit::stopStarting);
            }
        }

        /** 等缺省通道“在跑 + 排队”连续两次为 0，或到期。 */
        private void drainQueued(long deadline) throws InterruptedException {
            int idleRounds = 0;
            while (idleRounds < 2 && System.nanoTime() < deadline) {
                boolean idle = drained.stream().allMatch(l -> l.active() + l.waiting() == 0);
                idleRounds = idle ? idleRounds + 1 : 0;
                if (idleRounds < 2) {
                    Thread.sleep(POLL_MILLIS);
                }
            }
        }

        private List<ListenerConcurrencyLimit> allLimits() {
            List<ListenerConcurrencyLimit> all = new java.util.ArrayList<>(drained);
            all.addAll(stoppedAtOnce);
            return all;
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
