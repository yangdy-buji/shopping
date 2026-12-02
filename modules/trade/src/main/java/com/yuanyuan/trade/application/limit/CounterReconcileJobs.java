package com.yuanyuan.trade.application.limit;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 计数校正任务（专题“废单与资源补偿”§10：待付款配额每小时、限购计数每日；逻辑在 {@link CounterReconciler}）。
 * 差异需连续两轮一致才修正，所以待付款配额最迟约 2 小时、限购计数最迟约 2 天修正（变更 #100）。
 */
@Component
@Profile("worker")
class CounterReconcileJobs {

    static final String UNPAID = "trade.unpaid-quota-reconcile";
    static final String LIMIT = "trade.limit-count-reconcile";
    private static final Logger log = LoggerFactory.getLogger(CounterReconcileJobs.class);

    private final CounterReconciler reconciler;
    private final JobHeartbeat heartbeat;

    CounterReconcileJobs(CounterReconciler reconciler, JobHeartbeat heartbeat) {
        this.reconciler = reconciler;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 17 * * * *")
    @SchedulerLock(name = UNPAID, lockAtMostFor = "PT20M")
    public void unpaid() {
        report(UNPAID, reconciler.reconcileUnpaid());
    }

    @Scheduled(cron = "0 47 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = LIMIT, lockAtMostFor = "PT1H")
    public void limits() {
        report(LIMIT, reconciler.reconcileLimits());
    }

    private void report(String job, CounterReconciler.Result r) {
        if (r.mismatched() > 0) {
            log.warn("{}: mismatched={}, corrected={}", job, r.mismatched(), r.corrected());
        }
        heartbeat.success(job);
    }
}
