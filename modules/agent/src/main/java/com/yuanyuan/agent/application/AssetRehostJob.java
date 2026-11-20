package com.yuanyuan.agent.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 素材外部图片转存（平台 SPI 计划 G1b，platform-spi #734）：每分钟处理到期的转存行（每轮最多 20 张），见 {@link AssetRehostService}。
 * 开关 {@code agent.assets} 关闭时不处理。认领与回写都是条件更新，重跑与手动执行安全。
 */
@Component
@Profile("worker")
class AssetRehostJob {

    static final String NAME = "agent.asset-rehost";
    static final int BATCH_LIMIT = 20;

    private final AssetRehostService rehost;
    private final JobHeartbeat heartbeat;

    AssetRehostJob(AssetRehostService rehost, JobHeartbeat heartbeat) {
        this.rehost = rehost;
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelayString = "PT1M", initialDelayString = "PT1M")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT15M")
    public void run() {
        rehost.runDue(BATCH_LIMIT);
        heartbeat.success(NAME);
    }
}
