package com.yuanyuan.promotion.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 每分钟执行待发放的发券批次（名单批次异步执行；单张补发已同步完成）。 */
@Component
@Profile("worker")
class IssueBatchJob {

    static final String NAME = "promotion.issue-batches";

    private final IssueBatchRunner runner;
    private final JobHeartbeat heartbeat;

    IssueBatchJob(IssueBatchRunner runner, JobHeartbeat heartbeat) {
        this.runner = runner;
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void runPending() {
        for (String batchNo : runner.pending(10)) {
            runner.run(batchNo, false);
        }
        heartbeat.success(NAME);
    }
}
