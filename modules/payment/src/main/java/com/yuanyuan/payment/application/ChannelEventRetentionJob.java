package com.yuanyuan.payment.application;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.job.RetentionPurge;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import java.time.Clock;
import java.time.Duration;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 已消费渠道事件（channel_event）到期删除（变更 iteration-5 #842）：只删已终结（DONE / IGNORED）且收到超过
 * {@code payment.channel-event.retention-days}（缺省 30，不低于 7）天的行；重试已用尽的 FAILED 留给运营排查，满
 * {@code payment.channel-event.failed-retention-days}（缺省 90）天再删；还能重试的 FAILED 与 PENDING 留给重试任务；
 * AMOUNT_MISMATCH（金额不符，资金异常）不删。
 *
 * <p>channel_event 也是 (provider, event_id) 的去重表：渠道 webhook 最多重投 3 天、补拉只回看 2 小时，30 天之后不会再有同一事件进来。
 */
@Component
@Profile("worker")
class ChannelEventRetentionJob {

    static final String NAME = "payment.channel-event-retention";
    static final String RETENTION_KEY = "payment.channel-event.retention-days";
    static final String BATCH_KEY = "payment.channel-event.purge-batch-size";
    static final String FAILED_RETENTION_KEY = "payment.channel-event.failed-retention-days";
    static final Duration BUDGET = Duration.ofMinutes(25);

    private static final Logger log = LoggerFactory.getLogger(ChannelEventRetentionJob.class);

    private final ChannelEventMapper events;
    private final SysConfig config;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    ChannelEventRetentionJob(ChannelEventMapper events, SysConfig config, JobHeartbeat heartbeat, Clock clock) {
        this.events = events;
        this.config = config;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 47 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        int days = RetentionPurge.retentionDays(config, RETENTION_KEY, 30);
        int batch = RetentionPurge.batchSize(config, BATCH_KEY, 5000);
        long n = RetentionPurge.run(
                clock, BUDGET, RetentionPurge.cutoff(clock, days), batch, events::deleteSettledBefore);
        int failedDays = RetentionPurge.retentionDays(config, FAILED_RETENTION_KEY, 90);
        long failed = RetentionPurge.run(
                clock,
                BUDGET,
                RetentionPurge.cutoff(clock, failedDays),
                batch,
                (cutoff, limit) -> events.deleteExhaustedFailedBefore(cutoff, ChannelEventProcessor.MAX_RETRY, limit));
        log.info(
                "purged {} settled channel events older than {} days and {} exhausted failed ones older than {} days",
                n,
                days,
                failed,
                failedDays);
        heartbeat.success(NAME);
    }
}
