package com.yuanyuan;

import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

/**
 * 集成测试手动触发定时任务用。任务类只在 worker 角色装配，测试上下文是 web 角色，所以要自己建实例。
 *
 * <p>不能直接用 {@code createBean}：Spring Modulith 的事件登记自动配置在任何角色下都打开了 Spring 调度，{@code createBean} 会顺带把任务类的
 * {@code @Scheduled} 方法登记到后台线程。测试跑到任务的触发时刻（例如自动打单每分钟第 20 秒）时，后台线程会抢先改数据，用例偶发失败。
 */
public final class TestJobs {

    private TestJobs() {}

    /** 建任务实例（依赖注入与代理照常），并取消它的定时触发，只由测试调用。 */
    public static <T> T create(ApplicationContext context, Class<T> type) {
        T job = context.getAutowireCapableBeanFactory().createBean(type);
        context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class)
                .values()
                .forEach(p -> p.postProcessBeforeDestruction(job, type.getName()));
        return job;
    }
}
