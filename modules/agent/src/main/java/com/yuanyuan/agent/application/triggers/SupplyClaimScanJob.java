package com.yuanyuan.agent.application.triggers;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 索赔提交建议的定时扫描（AI1 动作 21，platform-spi #914 起）：worker，每小时扫一轮索赔草稿，见 {@link SupplyClaimTriggers#draftClaimSubmissions}。开关关闭时什么都不做。 */
@Component
@Profile("worker")
class SupplyClaimScanJob {

    static final String NAME = "agent.supply-claim-scan";

    private final SupplyClaimTriggers triggers;
    private final JobHeartbeat heartbeat;

    SupplyClaimScanJob(SupplyClaimTriggers triggers, JobHeartbeat heartbeat) {
        this.triggers = triggers;
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT7M")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        triggers.draftClaimSubmissions();
        heartbeat.success(NAME);
    }
}
