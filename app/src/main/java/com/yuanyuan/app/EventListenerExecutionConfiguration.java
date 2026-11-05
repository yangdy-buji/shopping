package com.yuanyuan.app;

import com.yuanyuan.common.event.ListenerConcurrencyLimit;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Executor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.scheduling.annotation.AsyncConfigurer;

/**
 * {@code @ApplicationModuleListener}（@Async）的执行器：每个任务一个虚拟线程，加并发上限（变更 iteration-5 #454）。
 * 仍用 SimpleAsyncTaskExecutor：OTel Agent 按这个类传递链路上下文，事件监听器的 traceId 不断。
 * 上限 {@code shop.events.listener-concurrency}（EVENT_LISTENER_CONCURRENCY），0 表示连接池的一半（至少 2）：留一半连接给请求线程与定时任务。
 */
@Configuration(proxyBeanMethods = false)
class EventListenerExecutionConfiguration implements AsyncConfigurer {

    private final int configured;
    private final int poolSize;
    private final ObjectProvider<MeterRegistry> meters;

    EventListenerExecutionConfiguration(
            @Value("${shop.events.listener-concurrency:0}") int configured,
            @Value("${spring.datasource.hikari.maximum-pool-size:20}") int poolSize,
            ObjectProvider<MeterRegistry> meters) {
        this.configured = configured;
        this.poolSize = poolSize;
        this.meters = meters;
    }

    static int limit(int configured, int poolSize) {
        return configured > 0 ? configured : Math.max(2, poolSize / 2);
    }

    @Override
    public Executor getAsyncExecutor() {
        SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("event-listener-");
        executor.setVirtualThreads(true);
        executor.setTaskDecorator(new ListenerConcurrencyLimit(limit(configured, poolSize), meters.getIfAvailable()));
        return executor;
    }
}
