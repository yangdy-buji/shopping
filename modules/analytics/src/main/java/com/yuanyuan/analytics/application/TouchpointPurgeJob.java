package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.infrastructure.AnalyticsRepository;
import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 触点保留 13 个月（引流页「模块与数据表」）：每月 1 日站点业务日时区 04:47 删除 13 个月前的触点，每批 1000 行。归因结果表保存了来源快照，不受影响。
 */
@Component
@Profile("worker")
class TouchpointPurgeJob {

    static final String NAME = "analytics.touchpoint-purge";
    static final int RETENTION_MONTHS = 13;

    private final AnalyticsRepository repo;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    TouchpointPurgeJob(AnalyticsRepository repo, JobHeartbeat heartbeat, Clock clock) {
        this.repo = repo;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 47 4 1 * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT1H")
    public void purge() {
        purgeBefore(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).minusMonths(RETENTION_MONTHS));
        heartbeat.success(NAME);
    }

    int purgeBefore(LocalDateTime cutoff) {
        int total = 0;
        int n;
        do {
            n = repo.purgeTouchpointsBefore(cutoff);
            total += n;
        } while (n > 0);
        return total;
    }
}
