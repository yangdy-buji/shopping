package com.yuanyuan.payment.application;

import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Duration;
import java.time.LocalDateTime;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 支付定时任务（worker 角色，@SchedulerLock + 心跳；登记在专题“超时与定时任务”），逻辑见 {@link PaymentCompensation}。 */
@Component
@Profile("worker")
class PaymentJobs {

    static final String TXN_QUERY = "payment.pending-txn-query";
    static final String REFUND_QUERY = "payment.pending-refund-query";
    static final String BACKFILL = "payment.event-backfill";
    static final String EVENT_RETRY = "payment.channel-event-retry";
    static final String EVIDENCE_REMINDER = "payment.dispute-evidence-reminder";

    private final PaymentCompensation comp;
    private final PaySupport s;
    private final JobHeartbeat heartbeat;
    private final DisputeEvidenceReminder reminder;

    PaymentJobs(PaymentCompensation comp, PaySupport s, JobHeartbeat heartbeat, DisputeEvidenceReminder reminder) {
        this.comp = comp;
        this.s = s;
        this.heartbeat = heartbeat;
        this.reminder = reminder;
    }

    /** 举证截止前 3 天提醒（每小时第 41 分；变更 iteration-4 #132）。 */
    @Scheduled(cron = "0 41 * * * *")
    @SchedulerLock(name = EVIDENCE_REMINDER, lockAtMostFor = "PT15M")
    public void disputeEvidenceReminder() {
        reminder.remind();
        heartbeat.success(EVIDENCE_REMINDER);
    }

    @Scheduled(cron = "0 * * * * *")
    @SchedulerLock(name = TXN_QUERY, lockAtMostFor = "PT5M")
    public void pendingTxnQuery() {
        comp.queryStaleTxns(s.nowUtc().minusMinutes(10));
        heartbeat.success(TXN_QUERY);
    }

    @Scheduled(cron = "30 * * * * *")
    @SchedulerLock(name = REFUND_QUERY, lockAtMostFor = "PT5M")
    public void pendingRefundQuery() {
        LocalDateTime now = s.nowUtc();
        comp.queryStaleRefunds(now.minusMinutes(1), now.minusMinutes(10));
        heartbeat.success(REFUND_QUERY);
    }

    @Scheduled(cron = "0 7 * * * *")
    @SchedulerLock(name = BACKFILL, lockAtMostFor = "PT30M")
    public void eventBackfill() {
        comp.backfill(Duration.ofHours(2));
        heartbeat.success(BACKFILL);
    }

    @Scheduled(cron = "15 */5 * * * *")
    @SchedulerLock(name = EVENT_RETRY, lockAtMostFor = "PT10M")
    public void channelEventRetry() {
        comp.retryEvents();
        heartbeat.success(EVENT_RETRY);
    }
}
