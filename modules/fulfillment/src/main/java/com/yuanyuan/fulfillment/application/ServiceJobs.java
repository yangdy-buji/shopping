package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.job.JobHeartbeat;
import java.util.List;
import java.util.function.Consumer;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 上门服务定时任务（worker 角色；迭代 6 切片 6A，登记在专题“超时与定时任务”）：
 * <ul>
 *   <li>fulfillment.slot-hold-expire：每分钟释放到期的时段占用（截止以 slot_hold.expires_at 为准）
 *   <li>fulfillment.service-dispatch：每 5 分钟重试自动派单
 *   <li>fulfillment.service-schedule：洛杉矶每天 09:20 待预约提醒（签收后 14 天起每 7 天）与 60 天到期取消
 *   <li>fulfillment.service-visit-remind：每小时第 25 分，上门前一天提醒
 *   <li>fulfillment.provider-license：洛杉矶每天 06:40 扫描资质到期（30 天提醒、到期停派）
 *   <li>fulfillment.service-proof-retention：洛杉矶每天 03:35 删除工单终结满 2 年的完工照片、签名与定位（变更 iteration-5 #285）
 * </ul>
 */
@Component
@Profile("worker")
public class ServiceJobs {

    static final String HOLD_EXPIRE = "fulfillment.slot-hold-expire";
    static final String DISPATCH = "fulfillment.service-dispatch";
    static final String SCHEDULE = "fulfillment.service-schedule";
    static final String VISIT = "fulfillment.service-visit-remind";
    static final String LICENSE = "fulfillment.provider-license";
    static final String PROOF_RETENTION = "fulfillment.service-proof-retention";
    private static final int BATCH = 500;

    private final ServiceAppointmentService service;
    private final JobHeartbeat heartbeat;

    ServiceJobs(ServiceAppointmentService service, JobHeartbeat heartbeat) {
        this.service = service;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "20 * * * * *")
    @SchedulerLock(name = HOLD_EXPIRE, lockAtMostFor = "PT50S")
    public void expireHolds() {
        each(HOLD_EXPIRE, service.dueHolds(BATCH), service::expireHold);
        heartbeat.success(HOLD_EXPIRE);
    }

    @Scheduled(cron = "0 */5 * * * *")
    @SchedulerLock(name = DISPATCH, lockAtMostFor = "PT4M")
    public void dispatch() {
        each(DISPATCH, service.dueDispatch(BATCH), service::dispatchOne);
        heartbeat.success(DISPATCH);
    }

    @Scheduled(cron = "0 20 9 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = SCHEDULE, lockAtMostFor = "PT1H")
    public void schedule() {
        each(SCHEDULE, service.dueExpire(BATCH), service::expireOne);
        each(SCHEDULE, service.dueReminders(BATCH), service::remindOne);
        heartbeat.success(SCHEDULE);
    }

    @Scheduled(cron = "0 25 * * * *")
    @SchedulerLock(name = VISIT, lockAtMostFor = "PT50M")
    public void visitReminders() {
        each(VISIT, service.dueVisitReminders(BATCH), service::visitRemindOne);
        heartbeat.success(VISIT);
    }

    @Scheduled(cron = "0 40 6 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = LICENSE, lockAtMostFor = "PT1H")
    public void licenses() {
        service.scanLicenses();
        heartbeat.success(LICENSE);
    }

    @Scheduled(cron = "0 35 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = PROOF_RETENTION, lockAtMostFor = "PT1H")
    public void proofRetention() {
        service.purgeExpiredProofs();
        heartbeat.success(PROOF_RETENTION);
    }

    private static void each(String job, List<String> nos, Consumer<String> action) {
        FulfillmentStore.eachIsolated(job, nos, no -> no, action);
    }
}
