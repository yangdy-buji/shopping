package com.yuanyuan.notification.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.events.search.CmsPagePublished;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 重大变更事件只登记批次，发送在任务里（变更 iteration-5 #525）。 */
@Component
class PolicyUpdateListener {

    private final PolicyUpdateService service;

    PolicyUpdateListener(PolicyUpdateService service) {
        this.service = service;
    }

    @ApplicationModuleListener
    void on(CmsPagePublished e) {
        service.register(e);
    }
}

/** 每分钟推进一批（worker）。 */
@Component
@Profile("worker")
class PolicyUpdateJob {

    static final String JOB = "notification.policy-update-dispatch";

    private final PolicyUpdateService service;
    private final JobHeartbeat heartbeat;

    PolicyUpdateJob(PolicyUpdateService service, JobHeartbeat heartbeat) {
        this.service = service;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "35 * * * * *")
    @SchedulerLock(name = JOB, lockAtMostFor = "PT10M")
    public void dispatch() {
        service.dispatchBatch();
        heartbeat.success(JOB);
    }
}
