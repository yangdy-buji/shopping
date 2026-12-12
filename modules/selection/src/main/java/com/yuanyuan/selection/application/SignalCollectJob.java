package com.yuanyuan.selection.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 每日热度信号采集 {@code selection.signal-collect}（worker；平台 SPI 计划 X1 步骤 7）：每天站点业务日时区 03:10 采集当天业务日；总开关关闭时直接结束。
 * 同一业务日重跑幂等，可手动执行（JobCatalog.MANUAL_ALLOWED）。逻辑在 {@link SignalCollector}。
 */
@Component
@Profile("worker")
class SignalCollectJob {

    static final String NAME = "selection.signal-collect";

    private final SignalCollector collector;
    private final SelectionSettings settings;
    private final JobHeartbeat heartbeat;

    SignalCollectJob(SignalCollector collector, SelectionSettings settings, JobHeartbeat heartbeat) {
        this.collector = collector;
        this.settings = settings;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 10 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT2H")
    public void run() {
        collector.collect(settings.today());
        heartbeat.success(NAME);
    }
}
