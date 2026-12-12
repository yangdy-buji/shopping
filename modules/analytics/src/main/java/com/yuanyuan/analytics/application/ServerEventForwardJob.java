package com.yuanyuan.analytics.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 漏斗事件转发 {@code analytics.event-forward}（worker，每分钟；平台 SPI 计划 K2 步骤 5）：一次最多 20 批（每批 ≤ 500 条），没有到期行即停。
 * 发件箱清理 {@code analytics.event-outbox-purge}（每天站点业务日时区 04:17）：删除超过保留期（默认 7 天）的已发送、已放弃行。
 */
@Component
@Profile("worker")
class ServerEventForwardJob {

    static final String FORWARD = "analytics.event-forward";
    static final String PURGE = "analytics.event-outbox-purge";
    static final int MAX_BATCHES = 20;

    private final ServerEventForwarder forwarder;
    private final JobHeartbeat heartbeat;

    ServerEventForwardJob(ServerEventForwarder forwarder, JobHeartbeat heartbeat) {
        this.forwarder = forwarder;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "15 * * * * *")
    @SchedulerLock(name = FORWARD, lockAtMostFor = "PT10M")
    public void forward() {
        for (int i = 0; i < MAX_BATCHES && forwarder.forwardOnce() > 0; i++) {
            // 逐批发送，直到没有到期行
        }
        heartbeat.success(FORWARD);
    }

    @Scheduled(cron = "0 17 4 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = PURGE, lockAtMostFor = "PT30M")
    public void purge() {
        forwarder.purge();
        heartbeat.success(PURGE);
    }
}
