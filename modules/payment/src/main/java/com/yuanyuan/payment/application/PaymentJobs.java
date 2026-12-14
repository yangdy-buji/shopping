package com.yuanyuan.payment.application;

import com.yuanyuan.common.config.SysConfig;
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
    static final String SHIPPING_UPLOAD = "payment.shipping-info-upload";

    /** 已提交渠道的退款处理中超过这么多天登记“处理中过久”待办（全局 review 第二轮 M1；不低于 1）。 */
    static final String PENDING_ALERT_DAYS = "payment.refund.pending-alert-days";

    static final int DEFAULT_PENDING_ALERT_DAYS = 7;

    private final PaymentCompensation comp;
    private final SysConfig config;
    private final PaySupport s;
    private final JobHeartbeat heartbeat;
    private final DisputeEvidenceReminder reminder;
    private final ShippingInfoService shipping;

    PaymentJobs(
            PaymentCompensation comp,
            PaySupport s,
            JobHeartbeat heartbeat,
            DisputeEvidenceReminder reminder,
            ShippingInfoService shipping,
            SysConfig config) {
        this.config = config;
        this.shipping = shipping;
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
        int days = Math.max(1, config.getInt(PENDING_ALERT_DAYS, DEFAULT_PENDING_ALERT_DAYS));
        comp.queryStaleRefunds(
                now.minusMinutes(1), now.minusMinutes(10), now.minusDays(days), "PENDING_OVER_" + days + "D");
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

    /** 小程序发货信息上传重试（中国站 cn-#36）：到期的 PENDING 行（每分钟第 45 秒）。美国站没有行，空跑。 */
    @Scheduled(cron = "45 * * * * *")
    @SchedulerLock(name = SHIPPING_UPLOAD, lockAtMostFor = "PT5M")
    public void shippingInfoUpload() {
        shipping.uploadDue();
        heartbeat.success(SHIPPING_UPLOAD);
    }
}
