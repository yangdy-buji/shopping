package com.yuanyuan.agent.application.triggers;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 供应链异常工单分诊的定时扫描（AI1 第二批，platform-spi #581）：worker，每 30 分钟扫一轮未处理工单，见 {@link OpsScanTriggers#triageSupplyExceptions}。 开关关闭时什么都不做。 */
@Component
@Profile("worker")
class SupplyTriageScanJob {

    static final String NAME = "agent.supply-triage-scan";

    private final OpsScanTriggers triggers;
    private final JobHeartbeat heartbeat;

    SupplyTriageScanJob(OpsScanTriggers triggers, JobHeartbeat heartbeat) {
        this.triggers = triggers;
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelayString = "PT30M", initialDelayString = "PT4M")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        triggers.triageSupplyExceptions();
        heartbeat.success(NAME);
    }
}
