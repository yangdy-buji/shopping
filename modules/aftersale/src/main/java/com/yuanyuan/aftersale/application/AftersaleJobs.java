package com.yuanyuan.aftersale.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 售后定时任务（worker 角色，@SchedulerLock + 心跳；登记在专题“超时与定时任务”）。 */
@Component
@Profile("worker")
class AftersaleJobs {

    static final String TIMEOUT = "aftersale.timeout";
    static final String COMPENSATE = "aftersale.compensate";
    private static final int MAX_PER_RUN = 500;

    private final AftersaleTimeoutService service;
    private final JobHeartbeat heartbeat;

    AftersaleJobs(AftersaleTimeoutService service, JobHeartbeat heartbeat) {
        this.service = service;
        this.heartbeat = heartbeat;
    }

    /** 每分钟扫描到期节点（AftersaleTimeoutJob），再扫退货在途超时（不限售后单状态，变更 iteration-5 #712）。 */
    @Scheduled(cron = "10 * * * * *")
    @SchedulerLock(name = TIMEOUT, lockAtMostFor = "PT10M")
    public void timeout() {
        service.scan(MAX_PER_RUN);
        service.scanOverdueReturns(MAX_PER_RUN);
        heartbeat.success(TIMEOUT);
    }

    /** 每分钟补发未发出的退款、未建出的补发单。 */
    @Scheduled(cron = "40 * * * * *")
    @SchedulerLock(name = COMPENSATE, lockAtMostFor = "PT5M")
    public void compensate() {
        service.compensate();
        heartbeat.success(COMPENSATE);
    }
}
