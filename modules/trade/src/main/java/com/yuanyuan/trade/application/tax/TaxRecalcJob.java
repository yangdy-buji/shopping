package com.yuanyuan.trade.application.tax;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 税务补算（交易“定时任务”：每小时，处理 tax_estimated 的子单）。逻辑在 {@link TaxRecalcService}。 */
@Component
@Profile("worker")
class TaxRecalcJob {

    static final String NAME = "trade.tax-recalc";
    private static final Logger log = LoggerFactory.getLogger(TaxRecalcJob.class);

    private final TaxRecalcService service;
    private final JobHeartbeat heartbeat;

    TaxRecalcJob(TaxRecalcService service, JobHeartbeat heartbeat) {
        this.service = service;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 23 * * * *")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        TaxRecalcService.RunResult r = service.runOnce();
        if (r.quoted() > 0 || r.pending() > 0) {
            log.info("tax recalc: quoted={}, committed={}, stillPending={}", r.quoted(), r.committed(), r.pending());
        }
        heartbeat.success(NAME);
    }
}
