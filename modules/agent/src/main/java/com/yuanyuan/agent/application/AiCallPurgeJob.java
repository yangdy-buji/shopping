package com.yuanyuan.agent.application;

import com.yuanyuan.agent.infrastructure.AgentRepository;
import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** AI 调用审计保留 13 个月（平台 SPI 计划 N1 步骤 5）：每月 1 日站点业务日时区 04:53 删除 13 个月前的 agt_ai_call，每批 1000 行。预算月表不删。 */
@Component
@Profile("worker")
class AiCallPurgeJob {

    static final String NAME = "agent.ai-call-purge";
    static final int RETENTION_MONTHS = 13;

    private final AgentRepository repo;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    AiCallPurgeJob(AgentRepository repo, JobHeartbeat heartbeat, Clock clock) {
        this.repo = repo;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 53 4 1 * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT1H")
    public void purge() {
        purgeBefore(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).minusMonths(RETENTION_MONTHS));
        heartbeat.success(NAME);
    }

    int purgeBefore(LocalDateTime cutoff) {
        int total = 0;
        int n;
        do {
            n = repo.purgeCallsBefore(cutoff);
            total += n;
        } while (n > 0);
        return total;
    }
}
