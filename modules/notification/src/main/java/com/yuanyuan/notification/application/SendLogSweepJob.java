package com.yuanyuan.notification.application;

import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 卡住的发送日志收尾（变更 iteration-5 #302）：PENDING 只应存在于重试窗口内。同步发送途中进程退出、或事件已不再补投时，没有任何路径会再碰这一行，
 * 超过 {@link #STALE_AFTER}（远长于最大退避 1 小时；updated_at 每次尝试都会刷新）仍未动的置 FAILED 并计指标，保证每一行都能到终态、能告警。
 * 这里不重发（重发见 {@link SyncSendRetryJob}）；被收尾的行如果还有载荷，任务下一轮读到终态就删除载荷。
 */
@Component
@Profile("worker")
class SendLogSweepJob {

    private static final Logger log = LoggerFactory.getLogger(SendLogSweepJob.class);

    static final String NAME = "notification.send-log-sweep";
    static final Duration STALE_AFTER = Duration.ofHours(6);
    static final String STALE_CODE = "NOTIFY_STALE_PENDING";

    private final JdbcClient jdbc;
    private final NotificationSendMetrics metrics;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    SendLogSweepJob(JdbcClient jdbc, NotificationSendMetrics metrics, JobHeartbeat heartbeat, Clock clock) {
        this.jdbc = jdbc;
        this.metrics = metrics;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 7/15 * * * *")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT10M")
    public void run() {
        int n = sweep();
        if (n > 0) {
            log.error("notification send log: {} rows stuck in PENDING marked FAILED", n);
            metrics.failed(NotificationSendMetrics.STALE_PENDING, n);
        }
        heartbeat.success(NAME);
    }

    int sweep() {
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        LocalDateTime cutoff = now.minus(STALE_AFTER);
        int total = 0;
        int n;
        do {
            n = jdbc.sql("""
                            UPDATE notification_send_log SET status = 'FAILED', error_code = :code, updated_at = :now
                             WHERE status = 'PENDING' AND updated_at < :cutoff LIMIT 1000""")
                    .param("code", STALE_CODE)
                    .param("now", now)
                    .param("cutoff", cutoff)
                    .update();
            total += n;
        } while (n > 0);
        return total;
    }
}
