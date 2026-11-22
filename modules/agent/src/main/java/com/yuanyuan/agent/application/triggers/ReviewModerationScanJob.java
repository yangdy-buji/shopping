package com.yuanyuan.agent.application.triggers;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 评价审核的定时扫描（平台 SPI 计划 AI1，platform-spi #562）：worker，每 15 分钟扫一页待审队列，见 {@link ReviewTriggers#scanModeration}。
 * 开关 {@code agent.triggers} 与 {@code agent.trigger.review-moderate} 都打开、动作网关打开时才调 AI。
 */
@Component
@Profile("worker")
class ReviewModerationScanJob {

    static final String NAME = "agent.review-moderate-scan";

    private final ReviewTriggers triggers;
    private final JobHeartbeat heartbeat;

    ReviewModerationScanJob(ReviewTriggers triggers, JobHeartbeat heartbeat) {
        this.triggers = triggers;
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelayString = "PT15M", initialDelayString = "PT3M")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        triggers.scanModeration();
        heartbeat.success(NAME);
    }
}
