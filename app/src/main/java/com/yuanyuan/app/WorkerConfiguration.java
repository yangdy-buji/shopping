package com.yuanyuan.app;

import javax.sql.DataSource;
import net.javacrumbs.shedlock.core.LockProvider;
import net.javacrumbs.shedlock.provider.jdbctemplate.JdbcTemplateLockProvider;
import net.javacrumbs.shedlock.spring.annotation.EnableSchedulerLock;
import org.springframework.boot.task.SimpleAsyncTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * worker 角色：定时任务（Spring 调度 + ShedLock，多实例只执行一份）、事件发布登记的补投与清理。
 * 定时任务一律加 {@code @SchedulerLock}；截止时间以业务表字段为准，扫表 + 读时判定（专题“超时与定时任务”）。
 */
@Configuration(proxyBeanMethods = false)
@Profile("worker")
@EnableScheduling
// order：排在运行结果拦截器（LOWEST_PRECEDENCE，JobRunAdvisorConfiguration）之外，没拿到锁的节点不记录运行（变更 iteration-5 #241）
@EnableSchedulerLock(defaultLockAtMostFor = "PT10M", order = Ordered.LOWEST_PRECEDENCE - 10)
public class WorkerConfiguration {

    /**
     * 固定间隔任务各自独立执行的调度器（见 {@link IndependentFixedDelayScheduler}）；线程命名、虚拟线程、关闭等待等沿用 Spring Boot 的
     * {@code spring.task.scheduling.*} 配置（由 builder 套用）。
     */
    @Bean
    TaskScheduler taskScheduler(SimpleAsyncTaskSchedulerBuilder builder) {
        return builder.configure(new IndependentFixedDelayScheduler());
    }

    @Bean
    LockProvider lockProvider(DataSource dataSource) {
        return new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
                .withJdbcTemplate(new JdbcTemplate(dataSource))
                .usingDbTime()
                .build());
    }
}
