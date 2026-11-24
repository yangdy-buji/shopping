package com.yuanyuan.b2b.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 站点上线确认（设计 22-B2B 贸易站 §4.3）：每分钟比对站点 build-info 的版本；没有等待上线的发布时不发请求，
 * 只每 10 分钟核对一次站点是不是仍显示最近发布的快照（漂移告警，不改状态）。
 */
@Component
@Profile("worker")
class SiteLiveCheckJob {

    static final String NAME = "b2b.site-live-check";

    private final SiteLiveChecker checker;
    private final JobHeartbeat heartbeat;

    SiteLiveCheckJob(SiteLiveChecker checker, JobHeartbeat heartbeat) {
        this.checker = checker;
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT5M")
    public void run() {
        checker.runOnce();
        heartbeat.success(NAME);
    }
}
