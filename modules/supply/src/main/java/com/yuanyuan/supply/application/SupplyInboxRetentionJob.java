package com.yuanyuan.supply.application;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.job.RetentionPurge;
import com.yuanyuan.supply.infrastructure.InboxRepository;
import java.time.Clock;
import java.time.Duration;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 供应商入站消息（supply_inbox）到期删除（变更 iteration-5 #842）：只删已处理（PROCESSED）且处理超过
 * {@code supply.inbox.retention-days}（缺省 30，不低于 7）天的行；FAILED 可在后台重新入队，满
 * {@code supply.inbox.failed-retention-days}（缺省 90）天再删；RECEIVED 还要消费，不删。
 * payload_enc 可能含收件人信息，不长期保留；webhook 健康检查看各主题最近收件时间，判定窗口远短于 30 天，不受影响。
 */
@Component
@Profile("worker")
class SupplyInboxRetentionJob {

    static final String NAME = "supply.inbox-retention";
    static final String RETENTION_KEY = "supply.inbox.retention-days";
    static final String BATCH_KEY = "supply.inbox.purge-batch-size";
    static final String FAILED_RETENTION_KEY = "supply.inbox.failed-retention-days";
    static final Duration BUDGET = Duration.ofMinutes(25);

    private static final Logger log = LoggerFactory.getLogger(SupplyInboxRetentionJob.class);

    private final InboxRepository inbox;
    private final SysConfig config;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    SupplyInboxRetentionJob(InboxRepository inbox, SysConfig config, JobHeartbeat heartbeat, Clock clock) {
        this.inbox = inbox;
        this.config = config;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 57 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        int days = RetentionPurge.retentionDays(config, RETENTION_KEY, 30);
        int batch = RetentionPurge.batchSize(config, BATCH_KEY, 1000);
        long n = RetentionPurge.run(
                clock, BUDGET, RetentionPurge.cutoff(clock, days), batch, inbox::deleteProcessedBefore);
        int failedDays = RetentionPurge.retentionDays(config, FAILED_RETENTION_KEY, 90);
        long failed = RetentionPurge.run(
                clock, BUDGET, RetentionPurge.cutoff(clock, failedDays), batch, inbox::deleteFailedBefore);
        log.info(
                "purged {} processed supply inbox rows older than {} days and {} failed ones older than {} days",
                n,
                days,
                failed,
                failedDays);
        heartbeat.success(NAME);
    }
}
