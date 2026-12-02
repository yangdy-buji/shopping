package com.yuanyuan.channel.logistics.application;

import com.yuanyuan.channel.logistics.infrastructure.LogisticsInboxMapper;
import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 入站载荷到期清理（变更 iteration-5 #330）：payload_enc 可含收件地址，只为排障留 90 天；承运商重投窗口远短于此。不可手动执行。 */
@Component
@Profile("worker")
public class LogisticsInboxRetentionJob {

    static final String NAME = "channel-logistics.webhook-inbox-retention";
    static final Duration RETENTION = Duration.ofDays(90);
    private static final int BATCH = 1000;

    private final LogisticsInboxMapper inbox;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    LogisticsInboxRetentionJob(LogisticsInboxMapper inbox, JobHeartbeat heartbeat, Clock clock) {
        this.inbox = inbox;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 52 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        LocalDateTime cutoff = LocalDateTime.ofInstant(clock.instant().minus(RETENTION), ZoneOffset.UTC);
        while (inbox.deleteOlderThan(cutoff, BATCH) == BATCH) {
            // 分批删，避免长事务
        }
        heartbeat.success(NAME);
    }
}
