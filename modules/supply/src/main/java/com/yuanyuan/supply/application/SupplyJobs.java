package com.yuanyuan.supply.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 供应链的 worker 任务（专题「超时与定时任务」登记）。只是调度外壳：逻辑在常驻的服务里（集成测试直接调用服务）。总开关 supply.enabled
 * 关闭时各服务直接返回；提交循环另看 supply.po.submit。
 */
@Component
@Profile("worker")
class SupplyJobs {

    static final String PO_SUBMIT = "supply.po-submit";
    static final String INBOX_CONSUME = "supply.inbox-consume";
    static final String PO_CANCEL = "supply.po-cancel";
    static final String PO_RECONCILE = "supply.po-reconcile";
    static final String WEBHOOK_HEALTH = "supply.webhook-health";
    static final String STOCK_PULL = "supply.stock-pull";
    static final String SLA_CHECK = "supply.sla-check";

    private final PurchaseOrderSubmitter submitter;
    private final SupplyInboxService inbox;
    private final CancelProcessor cancels;
    private final PoReconciler reconciler;
    private final WebhookHealthChecker webhookHealth;
    private final StockPuller stockPuller;
    private final SlaChecker sla;
    private final JobHeartbeat heartbeat;

    SupplyJobs(
            PurchaseOrderSubmitter submitter,
            SupplyInboxService inbox,
            CancelProcessor cancels,
            PoReconciler reconciler,
            WebhookHealthChecker webhookHealth,
            StockPuller stockPuller,
            SlaChecker sla,
            JobHeartbeat heartbeat) {
        this.submitter = submitter;
        this.inbox = inbox;
        this.cancels = cancels;
        this.reconciler = reconciler;
        this.webhookHealth = webhookHealth;
        this.stockPuller = stockPuller;
        this.sla = sla;
        this.heartbeat = heartbeat;
    }

    /** 采购单提交循环：每 30 秒扫 next_attempt_at 到期的采购单。 */
    @Scheduled(cron = "*/30 * * * * *")
    @SchedulerLock(name = PO_SUBMIT, lockAtMostFor = "PT10M")
    public void submit() {
        submitter.runDue();
        heartbeat.success(PO_SUBMIT);
    }

    /** Webhook 收件箱消费：每 10 秒。 */
    @Scheduled(cron = "5/10 * * * * *")
    @SchedulerLock(name = INBOX_CONSUME, lockAtMostFor = "PT5M")
    public void consume() {
        inbox.runDue();
        heartbeat.success(INBOX_CONSUME);
    }

    /** 采购单取消请求：每 30 秒。 */
    @Scheduled(cron = "15/30 * * * * *")
    @SchedulerLock(name = PO_CANCEL, lockAtMostFor = "PT10M")
    public void cancel() {
        cancels.runDue();
        heartbeat.success(PO_CANCEL);
    }

    /** 订单对账：每 15 分钟（第 3 分起）。 */
    @Scheduled(cron = "0 3/15 * * * *")
    @SchedulerLock(name = PO_RECONCILE, lockAtMostFor = "PT14M")
    public void reconcile() {
        reconciler.runDue();
        heartbeat.success(PO_RECONCILE);
    }

    /** Webhook 健康：每小时第 11 分。 */
    @Scheduled(cron = "0 11 * * * *")
    @SchedulerLock(name = WEBHOOK_HEALTH, lockAtMostFor = "PT30M")
    public void webhookHealth() {
        webhookHealth.runDue();
        heartbeat.success(WEBHOOK_HEALTH);
    }

    /** 库存拉取：每小时第 27 分（热度分层由游标决定实际拉取的变体）。 */
    @Scheduled(cron = "0 27 * * * *")
    @SchedulerLock(name = STOCK_PULL, lockAtMostFor = "PT50M")
    public void stockPull() {
        stockPuller.runDue();
        heartbeat.success(STOCK_PULL);
    }

    /** 提交 SLA：每 15 分钟（第 8 分起）。 */
    @Scheduled(cron = "0 8/15 * * * *")
    @SchedulerLock(name = SLA_CHECK, lockAtMostFor = "PT14M")
    public void slaCheck() {
        sla.runDue();
        heartbeat.success(SLA_CHECK);
    }
}
