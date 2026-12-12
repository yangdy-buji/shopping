package com.yuanyuan.selection.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 选品流水线 {@code selection.pipeline}（worker；平台 SPI 计划 X2 步骤 1）：每天站点业务日时区 04:30 起每小时一次（采集 03:10 之后）——当天还没跑就开跑，
 * 在等聚类批次的就看批次结果（已出继续、超时改同步兜底），当天已完成的直接结束。开关关闭时直接结束。可手动执行（JobCatalog.MANUAL_ALLOWED）。
 */
@Component
@Profile("worker")
class PipelineJob {

    static final String NAME = "selection.pipeline";

    private final PipelineRunner runner;
    private final JobHeartbeat heartbeat;

    PipelineJob(PipelineRunner runner, JobHeartbeat heartbeat) {
        this.runner = runner;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 30 4-23 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT2H")
    public void run() {
        runner.resumeWaiting();
        runner.run(runner.today());
        heartbeat.success(NAME);
    }
}
