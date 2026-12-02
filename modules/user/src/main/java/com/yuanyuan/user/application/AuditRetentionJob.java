package com.yuanyuan.user.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.user.domain.AuditRetentionPolicy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 审计日志到期删除（变更 iteration-5 #547）：先按 action 分类（{@link AuditRetentionPolicy}），一般操作满 1 年、其余满 7 年；操作人或工单在法律保留中的跳过。
 * 每轮每个 action 最多 20 批 × 1000 行，下一天接着删。不可逆：不开放手动执行。
 */
@Component
@Profile("worker")
class AuditRetentionJob {

    static final String JOB = "user.audit-retention";
    static final Duration ONE_YEAR = Duration.ofDays(365);
    static final Duration SEVEN_YEARS = Duration.ofDays(365L * 7 + 2);
    private static final int MAX_BATCHES = 20;
    private static final String NOT_HELD = """
             AND NOT EXISTS (SELECT 1 FROM legal_hold h WHERE h.released_at IS NULL
                             AND ((h.scope_type = 'USER' AND h.scope_id = CAST(operation_log.account_id AS CHAR))
                               OR (h.scope_type = 'CASE' AND operation_log.target_type = 'CASE'
                                   AND h.scope_id = operation_log.target_id)))""";

    private final JdbcClient jdbc;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    AuditRetentionJob(JdbcClient jdbc, JobHeartbeat heartbeat, Clock clock) {
        this.jdbc = jdbc;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 53 4 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = JOB, lockAtMostFor = "PT30M")
    public void purge() {
        JobRound.add(purgeAsOf(clock.instant()));
        heartbeat.success(JOB);
    }

    int purgeAsOf(Instant now) {
        int total = 0;
        LocalDateTime oneYear = LocalDateTime.ofInstant(now.minus(ONE_YEAR), ZoneOffset.UTC);
        LocalDateTime sevenYears = LocalDateTime.ofInstant(now.minus(SEVEN_YEARS), ZoneOffset.UTC);
        List<String> actions = jdbc.sql("SELECT DISTINCT action FROM operation_log WHERE created_at < :cutoff")
                .param("cutoff", oneYear)
                .query(String.class)
                .list();
        for (String action : actions) {
            total += deleteAction(action, AuditRetentionPolicy.oneYear(action) ? oneYear : sevenYears);
        }
        return total;
    }

    private int deleteAction(String action, LocalDateTime cutoff) {
        int total = 0;
        for (int i = 0; i < MAX_BATCHES; i++) {
            int n = jdbc.sql("DELETE FROM operation_log WHERE action = :action AND created_at < :cutoff"
                            + " " + NOT_HELD
                            + " LIMIT 1000")
                    .param("action", action)
                    .param("cutoff", cutoff)
                    .update();
            total += n;
            if (n < 1000) {
                break;
            }
        }
        return total;
    }
}
