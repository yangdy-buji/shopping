package com.yuanyuan.b2b.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 每天匿名化留存到期的联系人（设计 22-B2B 贸易站 §6.4，{@code b2b.retention-months}），删过期的邮箱更正记录（30 天）。 */
@Component("b2bRetentionJob")
@Profile("worker")
class RetentionJob {

    static final String NAME = "b2b.retention";

    private final ContactAnonymizer service;
    private final EmailChanges emailChanges;
    private final JobHeartbeat heartbeat;

    RetentionJob(ContactAnonymizer service, EmailChanges emailChanges, JobHeartbeat heartbeat) {
        this.service = service;
        this.emailChanges = emailChanges;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 41 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        try {
            emailChanges.purge();
        } finally {
            service.retain();
        }
        heartbeat.success(NAME);
    }
}
