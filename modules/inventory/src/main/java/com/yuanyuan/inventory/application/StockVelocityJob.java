package com.yuanyuan.inventory.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.inventory.infrastructure.SourcingMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** 每晚把近 30 天的 DEDUCT 流水汇总为各 offer × 仓的日均销量（stock_velocity），供选仓“库存覆盖天数”规则使用。 */
@Component
@Profile("worker")
class StockVelocityJob {

    static final String NAME = "inventory.stock-velocity";

    private final SourcingMapper mapper;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    StockVelocityJob(SourcingMapper mapper, JobHeartbeat heartbeat, Clock clock) {
        this.mapper = mapper;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 25 2 * * *", zone = "America/Los_Angeles")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    @Transactional
    public void refresh() {
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        mapper.refreshVelocity(now.minusDays(30), now);
        mapper.zeroStaleVelocity(now);
        heartbeat.success(NAME);
    }
}
