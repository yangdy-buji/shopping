package com.yuanyuan.user.application;

import com.yuanyuan.common.job.JobHeartbeat;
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
 * 每天清理 90 天前的风控判定记录（设计“保留 90 天”；不按月分区的原因见设计变更 iteration-2 #70）。分批删除，避免长事务。
 */
@Component
@Profile("worker")
class RiskDecisionPurgeJob {

    static final String NAME = "risk.purge-decisions";
    static final Duration RETENTION = Duration.ofDays(90);

    private final JdbcClient jdbc;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    RiskDecisionPurgeJob(JdbcClient jdbc, JobHeartbeat heartbeat, Clock clock) {
        this.jdbc = jdbc;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 17 4 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void purge() {
        purgeBefore(LocalDateTime.ofInstant(clock.instant().minus(RETENTION), ZoneOffset.UTC));
        heartbeat.success(NAME);
    }

    int purgeBefore(LocalDateTime cutoff) {
        int total = 0;
        int n;
        do {
            n = jdbc.sql("DELETE FROM risk_decision WHERE created_at < :cutoff LIMIT 1000")
                    .param("cutoff", cutoff)
                    .update();
            total += n;
        } while (n > 0);
        return total;
    }
}
