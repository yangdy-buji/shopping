package com.yuanyuan.app.job;

import com.yuanyuan.common.event.EventDeadLetterStore;
import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntUnaryOperator;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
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
 *   <li>放弃（死信，变更 iteration-5 #822）：每轮补投前把未完成且尝试次数 ≥ give-up-attempts 的登记移到 event_publication_dead
 *       （每批不超过 200 条、每批一个事务、每批一条 ERROR），不再自动重试；运营在后台排查监听器后手动重投。0 = 不放弃
 *   <li>每天分批删除已完成超过 7 天的记录（“非功能与安全基线”§5；每批一条语句一个事务，不再一条 SQL 删全部）与重投超过同样时长的死信痕迹
 * </ul>
 */
@Component
@Profile("worker")
public class EventPublicationMaintenanceJob {

    private static final Logger log = LoggerFactory.getLogger(EventPublicationMaintenanceJob.class);
    /** 一轮最多移走的批数（200 条一批）：监听器大面积故障时不让一轮补投任务超过锁时长，剩下的下一分钟继续。 */
    static final int MAX_MOVE_BATCHES = 50;
    /** 清理的时间预算，小于 events.purge-completed 的 lockAtMostFor（PT30M）：到点收工，剩下的第二天继续。 */
    static final Duration PURGE_BUDGET = Duration.ofMinutes(25);

    private final IncompleteEventPublications incomplete;
    private final EventDeadLetterStore deadLetters;
    private final JobHeartbeat heartbeat;
    private final Duration resubmitOlderThan;
    private final Duration retainCompleted;
    private final Duration baseBackoff;
    private final Duration maxBackoff;
    private final int alertAttempts;
    private final int giveUpAttempts;
    private final int purgeBatchSize;
    private final Clock clock;

    public EventPublicationMaintenanceJob(
            IncompleteEventPublications incomplete,
            EventDeadLetterStore deadLetters,
            JobHeartbeat heartbeat,
            @Value("${shop.events.resubmit-older-than:PT5M}") Duration resubmitOlderThan,
            @Value("${shop.events.retain-completed:P7D}") Duration retainCompleted,
            @Value("${shop.events.resubmit-backoff:PT1M}") Duration baseBackoff,
            @Value("${shop.events.resubmit-max-backoff:PT1H}") Duration maxBackoff,
            @Value("${shop.events.resubmit-alert-attempts:10}") int alertAttempts,
            @Value("${shop.events.resubmit-give-up-attempts:30}") int giveUpAttempts,
            @Value("${shop.events.purge-batch-size:5000}") int purgeBatchSize,
            Clock clock) {
        this.incomplete = incomplete;
        this.deadLetters = deadLetters;
        this.heartbeat = heartbeat;
        this.resubmitOlderThan = resubmitOlderThan;
        this.retainCompleted = retainCompleted;
        this.baseBackoff = baseBackoff;
        this.maxBackoff = maxBackoff;
        this.alertAttempts = alertAttempts;
        this.giveUpAttempts = giveUpAttempts;
        this.purgeBatchSize = Math.max(1, purgeBatchSize);
        this.clock = clock;
    }

    @Scheduled(cron = "0 * * * * *")
    @SchedulerLock(name = "events.resubmit-incomplete", lockAtMostFor = "PT5M")
    public void resubmitIncomplete() {
        Instant now = clock.instant();
        giveUpExhausted();
        incomplete.resubmitIncompletePublications(
                ResubmissionOptions.defaults().withMinAge(resubmitOlderThan).withFilter(p -> due(p, now)));
        heartbeat.success("events.resubmit-incomplete");
    }

    /**
     * 放弃：尝试次数到上限的登记移到死信表，循环到不足一批（或到本轮批数上限）。日志只带监听器、事件类型与条数，不带事件正文（可能含个人信息）。
     *
     * @return 本轮移走的条数
     */
    int giveUpExhausted() {
        if (giveUpAttempts <= 0) {
            return 0;
        }
        int total = 0;
        for (int i = 0; i < MAX_MOVE_BATCHES; i++) {
            List<EventDeadLetterStore.Moved> batch = deadLetters.moveExhausted(giveUpAttempts, resubmitOlderThan);
            if (batch.isEmpty()) {
                break;
            }
            total += batch.size();
            log.error(
                    "gave up {} event publication(s) after {} attempts, moved to dead letters (requeue in admin"
                            + " after fixing the listener): {}",
                    batch.size(),
                    giveUpAttempts,
                    summary(batch));
            if (batch.size() < EventDeadLetterStore.MOVE_BATCH) {
                break;
            }
        }
        return total;
    }

    /** 按“监听器 | 事件类型”汇总条数。 */
    static Map<String, Integer> summary(List<EventDeadLetterStore.Moved> batch) {
        Map<String, Integer> counts = new TreeMap<>();
        batch.forEach(m -> counts.merge(m.listenerId() + " | " + m.eventType(), 1, Integer::sum));
        return counts;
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
        Instant deadline = clock.instant().plus(PURGE_BUDGET);
        long completed = purgeInBatches(limit -> deadLetters.purgeCompleted(retainCompleted, limit), deadline);
        long requeued = purgeInBatches(limit -> deadLetters.purgeRequeued(retainCompleted, limit), deadline);
        log.info(
                "purged {} completed event publications and {} requeued dead letters older than {}",
                completed,
                requeued,
                retainCompleted);
        heartbeat.success("events.purge-completed");
    }

    /** 按批删除到不足一批为止；每批开始前检查时间预算，超了就停（剩下的下次继续）。 */
    long purgeInBatches(IntUnaryOperator deleteBatch, Instant deadline) {
        long total = 0;
        while (clock.instant().isBefore(deadline)) {
            int deleted = deleteBatch.applyAsInt(purgeBatchSize);
            total += deleted;
            if (deleted < purgeBatchSize) {
                break;
            }
        }
        return total;
    }
}
