package com.yuanyuan.app.ops;

import com.yuanyuan.common.job.JobHeartbeat;
import java.lang.reflect.Method;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.MergedAnnotation;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;

/**
 * 启动后按 {@code @Scheduled} 声明登记心跳周期（迭代 4 设计变更 #61）：任务名取同一方法上的 {@code @SchedulerLock(name)}
 * （与 {@link JobHeartbeat#success(String)} 的任务名一致，专题“超时与定时任务”按锁名登记），周期取 cron 相邻执行的最大间隔
 * 或 fixedRate / fixedDelay（占位符按环境解析）。没有调度锁的方法不登记（不是业务定时任务）。
 * 读注解而不读调度器内部的任务对象：Spring 7 把任务包成内部类，拿不到原方法。
 */
@Component
@Profile("worker")
class JobScheduleMetrics {

    private static final Logger log = LoggerFactory.getLogger(JobScheduleMetrics.class);
    static final String SCHEDULER_LOCK = "net.javacrumbs.shedlock.spring.annotation.SchedulerLock";
    /** 取样上限与跨度：至少看满 8 天（覆盖“只在白天跑”“工作日”的夜间与周末空档），高频表达式按次数封顶。 */
    private static final int CRON_MAX_SAMPLES = 20_000;

    private static final Duration CRON_SPAN = Duration.ofDays(8);

    private final ConfigurableListableBeanFactory beans;
    private final Environment env;
    private final JobHeartbeat heartbeat;

    JobScheduleMetrics(ConfigurableListableBeanFactory beans, Environment env, JobHeartbeat heartbeat) {
        this.beans = beans;
        this.env = env;
        this.heartbeat = heartbeat;
    }

    @EventListener(ApplicationReadyEvent.class)
    void register() {
        Map<String, Duration> jobs = new LinkedHashMap<>();
        for (String name : beans.getBeanNamesForType(Object.class, false, false)) {
            Class<?> type = beans.getType(name, false);
            if (type != null) {
                jobs.putAll(scan(ClassUtils.getUserClass(type), env));
            }
        }
        jobs.forEach(heartbeat::expect);
        log.info("job heartbeat periods registered: {}", jobs.size());
    }

    /** 任务名 → 周期（同名取较长周期）。 */
    static Map<String, Duration> scan(Class<?> type, Environment env) {
        Map<String, Duration> out = new LinkedHashMap<>();
        ReflectionUtils.doWithMethods(type, m -> {
            Map.Entry<String, Duration> e = job(m, env);
            if (e != null) {
                out.merge(e.getKey(), e.getValue(), (a, b) -> a.compareTo(b) >= 0 ? a : b);
            }
        });
        return out;
    }

    static Map.Entry<String, Duration> job(Method method, Environment env) {
        MergedAnnotations annotations = MergedAnnotations.from(method);
        MergedAnnotation<?> lock = annotations.get(SCHEDULER_LOCK);
        if (!lock.isPresent() || lock.getString("name").isBlank()) {
            return null;
        }
        Duration max = null;
        for (Scheduled s : annotations.stream(Scheduled.class)
                .map(MergedAnnotation::synthesize)
                .toList()) {
            Duration d = period(s, env);
            if (d != null && (max == null || d.compareTo(max) > 0)) {
                max = d;
            }
        }
        return max == null ? null : Map.entry(env.resolvePlaceholders(lock.getString("name")), max);
    }

    static Duration period(Scheduled s, Environment env) {
        String cron = env.resolvePlaceholders(s.cron());
        if (!cron.isEmpty() && !Scheduled.CRON_DISABLED.equals(cron)) {
            return cronPeriod(cron);
        }
        Duration rate = interval(s.fixedRate(), s.fixedRateString(), s.timeUnit(), env);
        return rate != null ? rate : interval(s.fixedDelay(), s.fixedDelayString(), s.timeUnit(), env);
    }

    private static Duration interval(long value, String text, TimeUnit unit, Environment env) {
        if (value > 0) {
            return Duration.of(value, unit.toChronoUnit());
        }
        String v = env.resolvePlaceholders(text).trim();
        if (v.isEmpty()) {
            return null;
        }
        if (v.chars().allMatch(Character::isDigit)) {
            return Duration.of(Long.parseLong(v), unit.toChronoUnit());
        }
        return Duration.parse(v);
    }

    /** cron 相邻执行的最大间隔（取接下来 8 天内的各次，覆盖“每小时第 N 分”“每天”“工作日”“只在某些小时”等不均匀的表达式）。 */
    static Duration cronPeriod(String expression) {
        CronExpression cron = CronExpression.parse(expression);
        LocalDateTime t = cron.next(LocalDateTime.of(2026, 1, 1, 0, 0));
        if (t == null) {
            return null;
        }
        LocalDateTime until = t.plus(CRON_SPAN);
        Duration max = Duration.ZERO;
        // 原来只取 8 次：0 30 4-23 * * * 只看到白天的 1 小时间隔，夜间 5 小时空档每晚被判超期（后台验收 2026-12-18）
        for (int i = 0; i < CRON_MAX_SAMPLES && t != null && t.isBefore(until); i++) {
            LocalDateTime next = cron.next(t);
            if (next == null) {
                break;
            }
            Duration d = Duration.between(t, next);
            if (d.compareTo(max) > 0) {
                max = d;
            }
            t = next;
        }
        return max.isZero() ? null : max;
    }
}
