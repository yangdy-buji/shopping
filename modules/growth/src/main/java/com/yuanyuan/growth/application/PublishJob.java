package com.yuanyuan.growth.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 社媒发布（平台 SPI 计划 G3 步骤 4、6）：每分钟处理到期的发布任务（每轮最多 20 个，含异步发布的状态查询与人工任务提醒），并预热 15 分钟内要发的帖子落地页。
 * 开关 growth.publish 关闭时整轮跳过（任务留在队列，打开后补发）。认领与回写都是带租约的条件更新，重跑与手动执行安全。
 */
@Component
@Profile("worker")
class PublishJob {

    static final String NAME = "growth.publish-due";
    static final int BATCH_LIMIT = 20;

    private final PublishExecutor executor;
    private final PrewarmService prewarm;
    private final GrowthSettings settings;
    private final JobHeartbeat heartbeat;

    PublishJob(PublishExecutor executor, PrewarmService prewarm, GrowthSettings settings, JobHeartbeat heartbeat) {
        this.executor = executor;
        this.prewarm = prewarm;
        this.settings = settings;
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT15M")
    public void run() {
        if (settings.publishEnabled()) {
            prewarm.run(BATCH_LIMIT);
        }
        executor.runDue(BATCH_LIMIT);
        heartbeat.success(NAME);
    }
}
