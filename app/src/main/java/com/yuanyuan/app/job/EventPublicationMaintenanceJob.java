package com.yuanyuan.app.job;

import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.modulith.events.CompletedEventPublications;
import org.springframework.modulith.events.EventPublication;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 事件发布登记维护（worker）：
 * <ul>
 *   <li>每分钟补投超过阈值仍未完成的事件（监听器失败、进程崩溃），监听器按 eventId 幂等。按已尝试次数退避（变更 platform-spi #935）：
 *       第 n 次补投距上一次至少 base × 2^(n-1)，上限 max-backoff。一直失败的监听器（如外部渠道拒绝）不再每分钟重试，
 *       不会耗尽渠道的调用额度（2026-12-05 dev 上税务冲回每分钟重试，用完 Stripe Tax 测试模式每天 1000 次计算）；
 *       尝试次数到 alert-attempts 时记一条 ERROR（告警），之后照常按上限间隔重试
 *   <li>每天删除已完成超过 7 天的记录（“非功能与安全基线”§5）
 * </ul>
 */
@Component
@Profile("worker")
public class EventPublicationMaintenanceJob {

    private static final Logger log = LoggerFactory.getLogger(EventPublicationMaintenanceJob.class);

    private final IncompleteEventPublications incomplete;
    private final CompletedEventPublications completed;
    private final JobHeartbeat heartbeat;
    private final Duration resubmitOlderThan;
    private final Duration retainCompleted;
    private final Duration baseBackoff;
    private final Duration maxBackoff;
    private final int alertAttempts;
    private final Clock clock;

    public EventPublicationMaintenanceJob(
            IncompleteEventPublications incomplete,
            CompletedEventPublications completed,
            JobHeartbeat heartbeat,
            @Value("${shop.events.resubmit-older-than:PT5M}") Duration resubmitOlderThan,
            @Value("${shop.events.retain-completed:P7D}") Duration retainCompleted,
            @Value("${shop.events.resubmit-backoff:PT1M}") Duration baseBackoff,
            @Value("${shop.events.resubmit-max-backoff:PT1H}") Duration maxBackoff,
            @Value("${shop.events.resubmit-alert-attempts:10}") int alertAttempts,
            Clock clock) {
        this.incomplete = incomplete;
        this.completed = completed;
        this.heartbeat = heartbeat;
        this.resubmitOlderThan = resubmitOlderThan;
        this.retainCompleted = retainCompleted;
        this.baseBackoff = baseBackoff;
        this.maxBackoff = maxBackoff;
        this.alertAttempts = alertAttempts;
        this.clock = clock;
    }

    @Scheduled(cron = "0 * * * * *")
    @SchedulerLock(name = "events.resubmit-incomplete", lockAtMostFor = "PT5M")
    public void resubmitIncomplete() {
        Instant now = clock.instant();
        incomplete.resubmitIncompletePublications(
                ResubmissionOptions.defaults().withMinAge(resubmitOlderThan).withFilter(p -> due(p, now)));
        heartbeat.success("events.resubmit-incomplete");
    }

    /** 本轮是否补投：从未补投过的照常补投；之后按已尝试次数退避。到告警次数时记 ERROR（只在那一次）。 */
    boolean due(EventPublication p, Instant now) {
        int attempts = p.getCompletionAttempts();
        if (attempts == alertAttempts) {
            log.error(
                    "event publication still failing after {} attempts, check the listener: listener event={} published={}",
                    attempts,
                    p.getEvent() == null ? "?" : p.getEvent().getClass().getSimpleName(),
                    p.getPublicationDate());
        }
        Instant last = p.getLastResubmissionDate();
        if (attempts <= 1 || last == null) {
            return true;
        }
        return !now.isBefore(last.plus(backoff(attempts, baseBackoff, maxBackoff)));
    }

    /** 第 attempts 次失败后的等待：base × 2^(attempts-1)，不超过 max。 */
    static Duration backoff(int attempts, Duration base, Duration max) {
        int exp = Math.min(Math.max(attempts - 1, 0), 20);
        Duration wait = base.multipliedBy(1L << exp);
        return wait.compareTo(max) > 0 ? max : wait;
    }

    @Scheduled(cron = "0 17 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = "events.purge-completed", lockAtMostFor = "PT30M")
    public void purgeCompleted() {
        completed.deletePublicationsOlderThan(retainCompleted);
        log.info("purged completed event publications older than {}", retainCompleted);
        heartbeat.success("events.purge-completed");
    }
}
