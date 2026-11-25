package com.yuanyuan.b2b.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 每 10 分钟：下次跟进到期、新商机超时未首次跟进的提醒（设计 22-B2B 贸易站 §5.3）。 */
@Component("b2bFollowRemindJob")
@Profile("worker")
class FollowRemindJob {

    static final String NAME = "b2b.follow-remind";

    private final FollowReminder service;
    private final JobHeartbeat heartbeat;

    FollowRemindJob(FollowReminder service, JobHeartbeat heartbeat) {
        this.service = service;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "30 */10 * * * *")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT9M")
    public void run() {
        service.remind();
        heartbeat.success(NAME);
    }
}
