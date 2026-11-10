package com.yuanyuan.app.ops;

import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.config.api.JobOpsApi;
import java.time.Clock;
import java.time.Instant;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.aopalliance.intercept.MethodInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.Advisor;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotationUtils;

/**
 * 回写定时任务运行结果（管理后台 #16，变更 iteration-5 #241）：拦截 {@code @SchedulerLock} 方法。排在 ShedLock 的拦截器之内
 * （见 WorkerConfiguration 的 order）：没拿到锁的节点不执行，也不记录。记录失败只告警，不影响任务本身。
 *
 * <p>同时开关本轮的逐条计数（{@link JobRound}，变更 iteration-5 #327）：全部失败时 JobHeartbeat 抛异常，这里记 FAILED。
 *
 * <p>只记异常类名：业务异常消息可能带个人信息（工程约定：日志与链路不得有明文个人信息）。
 */
@Configuration(proxyBeanMethods = false)
@Profile("worker")
class JobRunAdvisorConfiguration {

    private static final Logger log = LoggerFactory.getLogger(JobRunAdvisorConfiguration.class);

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static Advisor jobRunAdvisor(ObjectProvider<JobOpsApi> jobs, ObjectProvider<Clock> clock) {
        DefaultPointcutAdvisor advisor = new DefaultPointcutAdvisor(
                AnnotationMatchingPointcut.forMethodAnnotation(SchedulerLock.class), (MethodInterceptor) invocation -> {
                    SchedulerLock lock = AnnotationUtils.findAnnotation(invocation.getMethod(), SchedulerLock.class);
                    String job = lock == null ? "" : lock.name();
                    Clock c = clock.getObject();
                    Instant started = c.instant();
                    JobRound.open();
                    try {
                        Object result = invocation.proceed();
                        JobRound.Reported round = JobRound.reported();
                        record(
                                jobs,
                                new JobOpsApi.JobFinished(
                                        job,
                                        started,
                                        c.instant(),
                                        true,
                                        null,
                                        ManualJobRunner.isManual(),
                                        round.processed(),
                                        round.failed()));
                        return result;
                    } catch (Throwable t) {
                        JobRound.Reported round = JobRound.reported();
                        record(
                                jobs,
                                new JobOpsApi.JobFinished(
                                        job,
                                        started,
                                        c.instant(),
                                        false,
                                        t.getClass().getName(),
                                        ManualJobRunner.isManual(),
                                        round.processed(),
                                        round.failed()));
                        throw t;
                    } finally {
                        JobRound.close();
                    }
                });
        advisor.setOrder(Ordered.LOWEST_PRECEDENCE);
        return advisor;
    }

    private static void record(ObjectProvider<JobOpsApi> jobs, JobOpsApi.JobFinished finished) {
        try {
            jobs.getObject().recordFinished(finished);
        } catch (RuntimeException e) {
            log.warn(
                    "job run record failed: job={}, cause={}",
                    finished.job(),
                    e.getClass().getSimpleName());
        }
    }
}
