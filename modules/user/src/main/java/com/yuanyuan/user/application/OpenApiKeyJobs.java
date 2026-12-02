package com.yuanyuan.user.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 开放平台 API Key 每日清扫（worker，ShedLock + 心跳；登记在专题“超时与定时任务”），逻辑见 {@link OpenApiKeyHousekeeping}。 */
@Component
@Profile("worker")
class OpenApiKeyJobs {

    static final String NAME = "user.open-api-key-housekeeping";

    private final OpenApiKeyHousekeeping housekeeping;
    private final JobHeartbeat heartbeat;

    OpenApiKeyJobs(OpenApiKeyHousekeeping housekeeping, JobHeartbeat heartbeat) {
        this.housekeeping = housekeeping;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 23 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M", lockAtLeastFor = "PT5S")
    public void run() {
        housekeeping.expireDue();
        housekeeping.remindIdle();
        heartbeat.success(NAME);
    }
}
