package com.yuanyuan.product.application.offer;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 标签到期清理、规则打标（专题“模型扩展与打标”；登记在专题“超时与定时任务”）。 */
@Component
@Profile("worker")
class EntityTagJobs {

    static final String EXPIRY = "product.tag-expiry";
    static final String RULES = "product.tag-rule-apply";
    private static final int BATCH = 200;

    private final EntityTagService service;
    private final JobHeartbeat heartbeat;

    EntityTagJobs(EntityTagService service, JobHeartbeat heartbeat) {
        this.service = service;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 */5 * * * *")
    @SchedulerLock(name = EXPIRY, lockAtMostFor = "PT4M", lockAtLeastFor = "PT5S")
    public void expire() {
        while (service.expireDue(BATCH) == BATCH) {
            // 一批满了继续
        }
        heartbeat.success(EXPIRY);
    }

    @Scheduled(cron = "0 41 * * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = RULES, lockAtMostFor = "PT30M", lockAtLeastFor = "PT5S")
    public void applyRules() {
        service.applyRules();
        heartbeat.success(RULES);
    }
}
