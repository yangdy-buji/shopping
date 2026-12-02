package com.yuanyuan.search.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 每日低峰全量重建（worker）。调度锁防多实例重复触发；重建本身另持 search.rebuild-index 锁，与管理后台触发互斥。
 */
@Component
@Profile("worker")
class RebuildIndexJob {

    static final String JOB = "search.rebuild-index.daily";

    private final IndexRebuildService rebuild;
    private final JobHeartbeat heartbeat;

    RebuildIndexJob(IndexRebuildService rebuild, JobHeartbeat heartbeat) {
        this.rebuild = rebuild;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "${shop.search.rebuild.cron:0 20 4 * * *}", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = JOB, lockAtMostFor = "PT1H")
    public void run() {
        if (rebuild.rebuildIfIdle().isPresent()) {
            heartbeat.success(JOB);
        }
    }
}
