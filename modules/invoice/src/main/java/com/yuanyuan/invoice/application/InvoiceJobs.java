package com.yuanyuan.invoice.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 电子发票定时任务（worker 角色，@SchedulerLock + 心跳；登记在专题“超时与定时任务”，cn-#39）。 */
@Component
@Profile("worker")
class InvoiceJobs {

    static final String ISSUE = "invoice.issue";

    private final InvoiceProcessor processor;
    private final InvoiceSettings settings;
    private final JobHeartbeat heartbeat;

    InvoiceJobs(InvoiceProcessor processor, InvoiceSettings settings, JobHeartbeat heartbeat) {
        this.processor = processor;
        this.settings = settings;
        this.heartbeat = heartbeat;
    }

    /** 每分钟第 20 秒：提交到期的开票记录、查询开具中的记录。 */
    @Scheduled(cron = "20 * * * * *")
    @SchedulerLock(name = ISSUE, lockAtMostFor = "PT10M")
    public void issue() {
        if (settings.enabled()) {
            processor.processDue();
        }
        heartbeat.success(ISSUE);
    }
}
