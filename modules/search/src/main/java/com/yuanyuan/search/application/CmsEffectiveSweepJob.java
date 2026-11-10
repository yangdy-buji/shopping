package com.yuanyuan.search.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.search.api.CmsPageApi;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 定时生效的内容页到点再通告一次（变更 iteration-5 #526）：发布那一刻失效买家站缓存没有用，到点要再失效一次；Terms 也在这时更新条款版本。
 * 生效本身仍是读时判定，任务停了买家最迟 60 秒看到新版，只是这两件事晚一点。
 */
@Component
@Profile("worker")
class CmsEffectiveSweepJob {

    static final String JOB = "search.cms-effective-sweep";

    private final CmsPageApi cms;
    private final JobHeartbeat heartbeat;

    CmsEffectiveSweepJob(CmsPageApi cms, JobHeartbeat heartbeat) {
        this.cms = cms;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "20 * * * * *")
    @SchedulerLock(name = JOB, lockAtMostFor = "PT5M")
    public void sweep() {
        JobRound.add(cms.announceDueVersions());
        heartbeat.success(JOB);
    }
}
