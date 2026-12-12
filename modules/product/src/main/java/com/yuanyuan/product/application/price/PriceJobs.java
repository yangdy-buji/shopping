package com.yuanyuan.product.application.price;

import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Clock;
import java.time.Instant;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 价格定时任务（worker 角色；Spring 调度 + ShedLock，lockAtMostFor = 周期 × 2）。逻辑在
 * {@link PriceScheduleService}、{@link PriceSnapshotService}，测试直接调用它们。
 */
@Component
@Profile("worker")
class PriceJobs {

    private static final Logger log = LoggerFactory.getLogger(PriceJobs.class);

    private final PriceScheduleService schedule;
    private final PriceSnapshotService snapshot;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    PriceJobs(PriceScheduleService schedule, PriceSnapshotService snapshot, JobHeartbeat heartbeat, Clock clock) {
        this.schedule = schedule;
        this.snapshot = snapshot;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    /** 限时价、计划调价到点：每分钟。 */
    @Scheduled(cron = "0 * * * * *")
    @SchedulerLock(name = "product.price-schedule", lockAtMostFor = "PT2M", lockAtLeastFor = "PT5S")
    public void priceSchedule() {
        int n = schedule.runDue(clock.instant());
        if (n > 0) {
            log.info("price schedule handled {} rows", n);
        }
        heartbeat.success("product.price-schedule");
    }

    /** 每日快照与参考价：站点业务日时区 00:10 计算刚结束的业务日。 */
    @Scheduled(cron = "0 10 0 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = "product.price-daily", lockAtMostFor = "PT2H", lockAtLeastFor = "PT5S")
    public void priceDaily() {
        Instant now = clock.instant();
        int n = snapshot.run(PriceSnapshotService.lastClosedBizDate(now), now);
        log.info("price daily snapshot written for {} offers", n);
        heartbeat.success("product.price-daily");
    }
}
