package com.yuanyuan.app;

import com.yuanyuan.common.event.ListenerConcurrencyLimit;
import com.yuanyuan.common.event.ListenerExecutors;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Executor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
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
 */
@Configuration(proxyBeanMethods = false)
class EventListenerExecutionConfiguration implements AsyncConfigurer {

    private final int configured;
    private final int slowConfigured;
    private final int poolSize;
    private final ObjectProvider<MeterRegistry> meters;

    EventListenerExecutionConfiguration(
            @Value("${shop.events.listener-concurrency:0}") int configured,
            @Value("${shop.events.slow-listener-concurrency:0}") int slowConfigured,
            @Value("${spring.datasource.hikari.maximum-pool-size:20}") int poolSize,
            ObjectProvider<MeterRegistry> meters) {
        this.configured = configured;
        this.slowConfigured = slowConfigured;
        this.poolSize = poolSize;
        this.meters = meters;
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
        executor.setTaskDecorator(new ListenerConcurrencyLimit(
                slowLimit(slowConfigured, limit(configured, poolSize)),
                meters.getIfAvailable(),
                "shop.event.listener.slow"));
        return executor;
    }

    @Override
    public Executor getAsyncExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("event-listener-");
        executor.setVirtualThreads(true);
        executor.setTaskDecorator(new ListenerConcurrencyLimit(limit(configured, poolSize), meters.getIfAvailable()));
        return executor;
    }
}
