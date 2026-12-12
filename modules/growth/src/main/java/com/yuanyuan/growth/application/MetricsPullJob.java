package com.yuanyuan.growth.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 帖子指标拉取（平台 SPI 计划 G3 步骤 7）：每天站点业务日时区 05:40，见 {@link MetricsPuller}。开关 growth.publish 关闭时跳过。同日重跑覆盖，安全。 */
@Component
@Profile("worker")
class MetricsPullJob {

    static final String NAME = "growth.metrics-pull";

    private final MetricsPuller puller;
    private final GrowthSettings settings;
    private final JobHeartbeat heartbeat;

    MetricsPullJob(MetricsPuller puller, GrowthSettings settings, JobHeartbeat heartbeat) {
        this.puller = puller;
        this.settings = settings;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 40 5 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        if (settings.publishEnabled()) {
            puller.run();
        }
        heartbeat.success(NAME);
    }
}
