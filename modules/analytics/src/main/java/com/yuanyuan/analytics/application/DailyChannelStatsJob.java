package com.yuanyuan.analytics.application;

import com.yuanyuan.common.job.JobHeartbeat;
import java.time.LocalDate;
import java.util.Set;
import java.util.TreeSet;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 日汇总 {@code analytics.daily-channel-stats}（worker；平台 SPI 计划 K3 步骤 4）：每小时第 30 分（站点业务日时区）先补算已发货子单的毛利，
 * 再整日重算前一业务日与当天（00:30 那次即“汇总前一日”，其余为当天滚动），以及毛利有变化的子单的支付日。重算幂等，可手动执行。
 */
@Component
@Profile("worker")
class DailyChannelStatsJob {

    static final String NAME = "analytics.daily-channel-stats";

    private final DailyChannelStatsService stats;
    private final JobHeartbeat heartbeat;

    DailyChannelStatsJob(DailyChannelStatsService stats, JobHeartbeat heartbeat) {
        this.stats = stats;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 30 * * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        Set<LocalDate> days = new TreeSet<>(stats.fillMargins());
        LocalDate today = stats.today();
        days.add(today.minusDays(1));
        days.add(today);
        days.forEach(stats::recompute);
        heartbeat.success(NAME);
    }
}
