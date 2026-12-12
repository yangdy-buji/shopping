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
    static final String CLAIM_SYNC = "supply.claim-sync";
    static final String CLAIM_DEADLINE = "supply.claim-deadline";
    static final String WALLET_STATEMENT = "supply.wallet-statement";
    static final String WALLET_WATERMARK = "supply.wallet-watermark";

    private final PurchaseOrderSubmitter submitter;
    private final SupplyInboxService inbox;
    private final CancelProcessor cancels;
    private final PoReconciler reconciler;
    private final WebhookHealthChecker webhookHealth;
    private final StockPuller stockPuller;
    private final SlaChecker sla;
    private final JobHeartbeat heartbeat;
    private final ClaimTracker claims;
    private final WalletService wallets;

    SupplyJobs(
            PurchaseOrderSubmitter submitter,
            SupplyInboxService inbox,
            CancelProcessor cancels,
            PoReconciler reconciler,
            WebhookHealthChecker webhookHealth,
            StockPuller stockPuller,
            SlaChecker sla,
            JobHeartbeat heartbeat,
            ClaimTracker claims,
            WalletService wallets) {
        this.claims = claims;
        this.wallets = wallets;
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

    /** 索赔跟踪（S9）：每小时第 23 分，同步超过 6 小时没同步的在途索赔（webhook 同意后清空同步时间的立即取）。 */
    @Scheduled(cron = "0 23 * * * *")
    @SchedulerLock(name = CLAIM_SYNC, lockAtMostFor = "PT50M")
    public void claimSync() {
        claims.syncDue(200);
        heartbeat.success(CLAIM_SYNC);
    }

    /** 索赔截止提醒（S9）：每天站点业务日时区 05:10。 */
    @Scheduled(cron = "0 10 5 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = CLAIM_DEADLINE, lockAtMostFor = "PT30M")
    public void claimDeadline() {
        claims.deadlineCheck(500);
        heartbeat.success(CLAIM_DEADLINE);
    }

    /** 余额流水同步与对账（S9）：每天站点业务日时区 04:20，补拉前 3 天。 */
    @Scheduled(cron = "0 20 4 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = WALLET_STATEMENT, lockAtMostFor = "PT50M")
    public void walletStatement() {
        wallets.dailyRun();
        heartbeat.success(WALLET_STATEMENT);
    }

    /** 余额水位与无交易告警（S9）：每小时第 41 分。 */
    @Scheduled(cron = "0 41 * * * *")
    @SchedulerLock(name = WALLET_WATERMARK, lockAtMostFor = "PT30M")
    public void walletWatermark() {
        wallets.watermark();
        heartbeat.success(WALLET_WATERMARK);
    }
}
