package com.yuanyuan.app.job;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.job.RetentionPurge;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 监听器消费记录（consumed_event，归属 infra）到期删除（变更 iteration-5 #842）：缺省保留 30 天（运行参数
 * {@code events.consumed.retention-days}，不低于 7 天），每批 {@code events.consumed.purge-batch-size} 条。
 *
 * <p>为什么 30 天够：消费记录只挡同一事件对同一监听器的重复投递。补投到放弃约一天多（之后进死信）；死信手动重投的是没有完成的投递，
 * 监听器的业务写入与消费记录同成同败，没完成就没有记录，删不删旧记录都会照常处理一次。事件 id 随机生成，不会在 30 天后撞上旧记录。
 */
@Component
@Profile("worker")
public class ConsumedEventRetentionJob {

    static final String NAME = "events.consumed-retention";
    static final String RETENTION_KEY = "events.consumed.retention-days";
    static final String BATCH_KEY = "events.consumed.purge-batch-size";
    /** 时间预算，小于锁时长 PT30M。 */
    static final Duration BUDGET = Duration.ofMinutes(25);

    private static final Logger log = LoggerFactory.getLogger(ConsumedEventRetentionJob.class);

    private final JdbcClient jdbc;
    private final SysConfig config;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    public ConsumedEventRetentionJob(JdbcClient jdbc, SysConfig config, JobHeartbeat heartbeat, Clock clock) {
        this.jdbc = jdbc;
        this.config = config;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 22 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        int days = RetentionPurge.retentionDays(config, RETENTION_KEY, 30);
        int batch = RetentionPurge.batchSize(config, BATCH_KEY, 5000);
        long n = RetentionPurge.run(clock, BUDGET, RetentionPurge.cutoff(clock, days), batch, this::deleteBatch);
        log.info("purged {} consumed_event rows older than {} days", n, days);
        heartbeat.success(NAME);
    }

    int deleteBatch(LocalDateTime cutoff, int limit) {
        return jdbc.sql("DELETE FROM consumed_event WHERE consumed_at < ? LIMIT ?")
                .params(cutoff, limit)
                .update();
    }
}
