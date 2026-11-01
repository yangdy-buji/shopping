package com.yuanyuan.search.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 部署后自动触发首次全量重建（worker）：应用启动后按固定间隔检测，索引别名不存在（或仍是增量引导出的 item_v1）时重建一次，
 * 成功后本进程不再检测。用周期检测而不是只在启动时检测一次：OpenSearch 可能晚于应用就绪（不可用不阻止启动）。
 * 调度锁防多个 worker 同时检测；重建本身另持 search.rebuild-index 锁，与每日重建、后台触发互斥。
 * 心跳：已有全量索引（或本次重建成功）后每个周期上报；一直未能完成首次重建时心跳不更新，按基线告警。
 */
@Component
@Profile("worker")
class IndexBootstrapJob {

    static final String JOB = "search.index-bootstrap";

    private final IndexRebuildService rebuild;
    private final JobHeartbeat heartbeat;
    private volatile boolean done;

    IndexBootstrapJob(IndexRebuildService rebuild, JobHeartbeat heartbeat) {
        this.rebuild = rebuild;
        this.heartbeat = heartbeat;
    }

    @Scheduled(
            initialDelayString = "${shop.search.bootstrap.initial-delay:PT30S}",
            fixedDelayString = "${shop.search.bootstrap.interval:PT1M}")
    @SchedulerLock(name = JOB, lockAtMostFor = "PT1H")
    public void run() {
        if (!done) {
            done = rebuild.initialBuildIfNeeded();
        }
        if (done) {
            heartbeat.success(JOB);
        }
    }

    boolean done() {
        return done;
    }
}
