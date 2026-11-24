package com.yuanyuan.b2b.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 站点发布（设计 22-B2B 贸易站 §4.3）：每 30 秒处理手动请求、回滚与到期的自动发布。重跑与手动执行安全（条件更新）。 */
@Component
@Profile("worker")
class SitePublishJob {

    static final String NAME = "b2b.site-publish";

    private final SitePublisher publisher;
    private final JobHeartbeat heartbeat;

    SitePublishJob(SitePublisher publisher, JobHeartbeat heartbeat) {
        this.publisher = publisher;
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelayString = "PT30S", initialDelayString = "PT1M")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT15M")
    public void run() {
        // 首次发布要传全部图片，可能超过三个周期：构建期间持续上报，心跳告警才不会误报
        publisher.runOnce(() -> heartbeat.success(NAME));
        heartbeat.success(NAME);
    }
}
