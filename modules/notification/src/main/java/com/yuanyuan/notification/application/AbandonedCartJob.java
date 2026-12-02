package com.yuanyuan.notification.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 弃购邮件定时任务（通知与统计 §2.1：每小时；worker 角色，ShedLock 多实例只执行一份）。 */
@Component
@Profile("worker")
class AbandonedCartJob {

    static final String NAME = "notification.abandoned-cart";

    private final AbandonedCartService service;
    private final JobHeartbeat heartbeat;

    AbandonedCartJob(AbandonedCartService service, JobHeartbeat heartbeat) {
        this.service = service;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 13 * * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT50M")
    public void run() {
        service.run();
        heartbeat.success(NAME);
    }
}
