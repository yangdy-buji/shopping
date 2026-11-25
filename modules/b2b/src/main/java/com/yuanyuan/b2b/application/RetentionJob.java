package com.yuanyuan.b2b.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 每天匿名化留存到期的联系人（设计 22-B2B 贸易站 §6.4，{@code b2b.retention-months}）。 */
@Component("b2bRetentionJob")
@Profile("worker")
class RetentionJob {

    static final String NAME = "b2b.retention";

    private final ContactAnonymizer service;
    private final JobHeartbeat heartbeat;

    RetentionJob(ContactAnonymizer service, JobHeartbeat heartbeat) {
        this.service = service;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 41 3 * * *", zone = "America/Los_Angeles")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        service.retain();
        heartbeat.success(NAME);
    }
}
