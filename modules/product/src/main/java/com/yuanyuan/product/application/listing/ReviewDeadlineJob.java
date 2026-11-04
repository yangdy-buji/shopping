package com.yuanyuan.product.application.listing;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 发品审核超时告警（worker，ShedLock + 心跳；登记在专题“超时与定时任务”），逻辑见 {@link ListingReviewEscalation}。 */
@Component
@Profile("worker")
class ReviewDeadlineJob {

    static final String NAME = "product.listing-review-deadline";

    private final ListingReviewEscalation escalation;
    private final JobHeartbeat heartbeat;

    ReviewDeadlineJob(ListingReviewEscalation escalation, JobHeartbeat heartbeat) {
        this.escalation = escalation;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 */15 * * * *")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT10M", lockAtLeastFor = "PT5S")
    public void run() {
        escalation.escalateDue();
        heartbeat.success(NAME);
    }
}
