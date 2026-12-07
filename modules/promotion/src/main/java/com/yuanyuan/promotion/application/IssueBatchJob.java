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

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(IssueBatchJob.class);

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
            try {
                runner.run(batchNo, false);
            } catch (RuntimeException e) {
                // 一个批次出错不挡住同轮后面的批次；它停在 RUNNING，租期过后会被重新认领
                log.error("发券批次 {} 执行失败（{}），租期过后重试", batchNo, e.getClass().getSimpleName());
            }
        }
        heartbeat.success(NAME);
    }
}
