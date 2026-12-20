package com.yuanyuan.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.TaskScheduler;

/** worker 角色实际装配的调度器就是 {@link IndependentFixedDelayScheduler}，并沿用虚拟线程配置（全局 review 2026-12-19 R-01）。 */
class WorkerSchedulerWiringTest {

    @Test
    void workerUsesTheIndependentFixedDelaySchedulerOnVirtualThreads() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
                .withUserConfiguration(WorkerConfiguration.class)
                .withBean(DataSource.class, () -> mock(DataSource.class))
                .withInitializer(ctx -> ctx.getEnvironment().setActiveProfiles("worker"))
                .withPropertyValues("spring.threads.virtual.enabled=true")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(TaskScheduler.class);
                    TaskScheduler scheduler = ctx.getBean(TaskScheduler.class);
                    assertThat(scheduler).isInstanceOf(IndependentFixedDelayScheduler.class);
                    AtomicBoolean virtual = new AtomicBoolean();
                    CountDownLatch ran = new CountDownLatch(1);
                    scheduler.scheduleWithFixedDelay(
                            () -> {
                                virtual.set(Thread.currentThread().isVirtual());
                                ran.countDown();
                            },
                            java.time.Duration.ofMinutes(1));
                    assertThat(ran.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThat(virtual).isTrue();
                });
    }
}
