package com.yuanyuan.report.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.report.domain.BusinessDay;
import java.time.Clock;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 报表模块的每日巡检与汇总（worker；登记在专题“超时与定时任务”）。均处理前一业务日（America/Los_Angeles），可重跑（结果表幂等）。
 *
 * <ul>
 *   <li>report.consistency-check 洛杉矶 03:00：钱货互锁禁止组合巡检（迁自 trade.consistency-check）
 *   <li>report.amount-check 洛杉矶 03:20：金额一致性巡检（设计 AmountCheckJob）
 *   <li>report.inventory-recon 洛杉矶 03:40：库存每日对账（变更 iteration-4 #383）
 *   <li>report.recon-summary 洛杉矶 04:00：每日对账差异汇总与连续零差异天数（在两项巡检之后）
 * </ul>
 */
@Component
@Profile("worker")
class ReportJobs {

    static final String CONSISTENCY = "report.consistency-check";
    static final String AMOUNT = "report.amount-check";
    static final String SUMMARY = "report.recon-summary";
    static final String INVENTORY = "report.inventory-recon";

    private final ConsistencyCheckService consistency;
    private final AmountCheckService amount;
    private final ReconciliationService reconciliation;
    private final InventoryReconService inventory;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    ReportJobs(
            ConsistencyCheckService consistency,
            AmountCheckService amount,
            ReconciliationService reconciliation,
            InventoryReconService inventory,
            JobHeartbeat heartbeat,
            Clock clock) {
        this.consistency = consistency;
        this.amount = amount;
        this.reconciliation = reconciliation;
        this.inventory = inventory;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 0 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = CONSISTENCY, lockAtMostFor = "PT2H")
    public void consistencyCheck() {
        consistency.run(BusinessDay.previous(clock));
        heartbeat.success(CONSISTENCY);
    }

    @Scheduled(cron = "0 20 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = AMOUNT, lockAtMostFor = "PT2H")
    public void amountCheck() {
        amount.run(BusinessDay.previous(clock));
        heartbeat.success(AMOUNT);
    }

    @Scheduled(cron = "0 40 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = INVENTORY, lockAtMostFor = "PT1H")
    public void inventoryRecon() {
        inventory.run(BusinessDay.previous(clock));
        heartbeat.success(INVENTORY);
    }

    @Scheduled(cron = "0 0 4 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = SUMMARY, lockAtMostFor = "PT1H")
    public void reconSummary() {
        reconciliation.snapshot(BusinessDay.previous(clock));
        heartbeat.success(SUMMARY);
    }
}
