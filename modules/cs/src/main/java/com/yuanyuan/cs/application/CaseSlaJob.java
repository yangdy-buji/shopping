package com.yuanyuan.cs.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 工单超时升级与自动分派兜底（设计 §6“CaseSlaJob 每 5 分钟”；登记在专题“超时与定时任务”）。 */
@Component
@Profile("worker")
class CaseSlaJob {

    static final String NAME = "cs.case-sla";
    static final int BATCH = 200;
    /** 一轮最多处理的批数：积压很多时不把锁占满。 */
    static final int MAX_BATCHES = 20;

    private final CaseSlaService service;
    private final JobHeartbeat heartbeat;

    CaseSlaJob(CaseSlaService service, JobHeartbeat heartbeat) {
        this.service = service;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "30 */5 * * * *")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT4M", lockAtLeastFor = "PT5S")
    public void run() {
        for (int i = 0; i < MAX_BATCHES; i++) {
            if (service.sweep(BATCH) < BATCH) {
                break;
            }
        }
        service.assignPending(BATCH);
        heartbeat.success(NAME);
    }
}
