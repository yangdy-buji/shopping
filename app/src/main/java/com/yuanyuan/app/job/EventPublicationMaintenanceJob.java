package com.yuanyuan.app.job;

import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Duration;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.modulith.events.CompletedEventPublications;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 事件发布登记维护（worker）：
 * <ul>
 *   <li>每分钟补投超过阈值仍未完成的事件（监听器失败、进程崩溃），监听器按 eventId 幂等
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

    public EventPublicationMaintenanceJob(
            IncompleteEventPublications incomplete,
            CompletedEventPublications completed,
            JobHeartbeat heartbeat,
            @Value("${shop.events.resubmit-older-than:PT5M}") Duration resubmitOlderThan,
            @Value("${shop.events.retain-completed:P7D}") Duration retainCompleted) {
        this.incomplete = incomplete;
        this.completed = completed;
        this.heartbeat = heartbeat;
        this.resubmitOlderThan = resubmitOlderThan;
        this.retainCompleted = retainCompleted;
    }

    @Scheduled(cron = "0 * * * * *")
    @SchedulerLock(name = "events.resubmit-incomplete", lockAtMostFor = "PT5M")
    public void resubmitIncomplete() {
        incomplete.resubmitIncompletePublicationsOlderThan(resubmitOlderThan);
        heartbeat.success("events.resubmit-incomplete");
    }

    @Scheduled(cron = "0 17 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = "events.purge-completed", lockAtMostFor = "PT30M")
    public void purgeCompleted() {
        completed.deletePublicationsOlderThan(retainCompleted);
        log.info("purged completed event publications older than {}", retainCompleted);
        heartbeat.success("events.purge-completed");
    }
}
