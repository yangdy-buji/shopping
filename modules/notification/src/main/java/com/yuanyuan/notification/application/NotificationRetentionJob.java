package com.yuanyuan.notification.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.notification.infrastructure.InboxMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 通知数据的到期删除（隐私与合规“留存期限”；通知与统计 §4、§5；一期收尾 A1 / A3，变更 iteration-4 #308、#313）：
 * 站内信保留 180 天，发送日志（只有哈希）保留 2 年。分批删除，避免长事务。
 */
@Component
@Profile("worker")
class NotificationRetentionJob {

    static final String NAME = "notification.retention-purge";
    static final Duration INBOX_RETENTION = Duration.ofDays(180);
    static final Duration SEND_LOG_RETENTION = Duration.ofDays(730);

    private final InboxMapper inbox;
    private final JdbcClient jdbc;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    NotificationRetentionJob(InboxMapper inbox, JdbcClient jdbc, JobHeartbeat heartbeat, Clock clock) {
        this.inbox = inbox;
        this.jdbc = jdbc;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 27 4 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void purge() {
        purgeInboxBefore(cutoff(INBOX_RETENTION));
        purgeSendLogBefore(cutoff(SEND_LOG_RETENTION));
        heartbeat.success(NAME);
    }

    int purgeInboxBefore(LocalDateTime cutoff) {
        int total = 0;
        int n;
        do {
            n = inbox.purgeBefore(cutoff);
            total += n;
        } while (n > 0);
        return total;
    }

    int purgeSendLogBefore(LocalDateTime cutoff) {
        int total = 0;
        int n;
        do {
            n = jdbc.sql("DELETE FROM notification_send_log WHERE created_at < :cutoff LIMIT 1000")
                    .param("cutoff", cutoff)
                    .update();
            total += n;
        } while (n > 0);
        return total;
    }

    private LocalDateTime cutoff(Duration retention) {
        return LocalDateTime.ofInstant(clock.instant().minus(retention), ZoneOffset.UTC);
    }
}
