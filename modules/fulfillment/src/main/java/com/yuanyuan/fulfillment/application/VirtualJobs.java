package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 虚拟履约定时任务（worker 角色；迭代 5 切片 5A，变更 iteration-5 #6、#4；登记在专题“超时与定时任务”）：
 * <ul>
 *   <li>fulfillment.voucher-expire：每日站点业务日时区 00:20 处理已到期的服务券（voucher.idx_expire）
 *   <li>fulfillment.voucher-expiry-remind：每日站点业务日时区 09:10 到期前 7 天提醒
 *   <li>fulfillment.virtual-retry：每 10 分钟重试失败的发券 / 发凭证（fulfillment_order.idx_retry）
 * </ul>
 */
@Component
@Profile("worker")
public class VirtualJobs {

    static final String VOUCHER_EXPIRE = "fulfillment.voucher-expire";
    static final String VOUCHER_REMIND = "fulfillment.voucher-expiry-remind";
    static final String VIRTUAL_RETRY = "fulfillment.virtual-retry";

    private final VirtualLifecycle lifecycle;
    private final JobHeartbeat heartbeat;

    VirtualJobs(VirtualLifecycle lifecycle, JobHeartbeat heartbeat) {
        this.lifecycle = lifecycle;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 20 0 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = VOUCHER_EXPIRE, lockAtMostFor = "PT1H")
    public void expire() {
        lifecycle.expireDue(50_000);
        heartbeat.success(VOUCHER_EXPIRE);
    }

    @Scheduled(cron = "0 10 9 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = VOUCHER_REMIND, lockAtMostFor = "PT1H")
    public void remind() {
        lifecycle.remindExpiring(50_000);
        heartbeat.success(VOUCHER_REMIND);
    }

    @Scheduled(cron = "0 */10 * * * *")
    @SchedulerLock(name = VIRTUAL_RETRY, lockAtMostFor = "PT9M")
    public void retry() {
        lifecycle.retryDue(200);
        heartbeat.success(VIRTUAL_RETRY);
    }
}
