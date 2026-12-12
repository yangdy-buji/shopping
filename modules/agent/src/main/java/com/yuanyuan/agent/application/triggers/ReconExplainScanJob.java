package com.yuanyuan.agent.application.triggers;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 对账差异原因说明的定时扫描（AI1 第二批，platform-spi #583）：worker，每天站点业务日时区 05:30（渠道日对账 UTC 03:00 之后），见 {@link OpsScanTriggers#explainReconDiffs}。 开关关闭时什么都不做。 */
@Component
@Profile("worker")
class ReconExplainScanJob {

    static final String NAME = "agent.recon-explain-scan";

    private final OpsScanTriggers triggers;
    private final JobHeartbeat heartbeat;

    ReconExplainScanJob(OpsScanTriggers triggers, JobHeartbeat heartbeat) {
        this.triggers = triggers;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 30 5 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        triggers.explainReconDiffs();
        heartbeat.success(NAME);
    }
}
