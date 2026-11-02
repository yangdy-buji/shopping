package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Clock;
import java.time.LocalDate;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 钱货互锁禁止组合巡检任务（专题“交易状态机与钱货一致性”§7）：洛杉矶每日 03:00 巡检前一业务日有变化的子单。 */
@Component
@Profile("worker")
class ConsistencyCheckJob {

    static final String NAME = "trade.consistency-check";

    private final ConsistencyCheckService service;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    ConsistencyCheckJob(ConsistencyCheckService service, JobHeartbeat heartbeat, Clock clock) {
        this.service = service;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 0 3 * * *", zone = "America/Los_Angeles")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT2H")
    public void run() {
        service.run(LocalDate.now(clock.withZone(ConsistencyCheckService.BUSINESS_ZONE))
                .minusDays(1));
        heartbeat.success(NAME);
    }
}
