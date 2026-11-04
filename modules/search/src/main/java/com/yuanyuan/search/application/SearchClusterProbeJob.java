package com.yuanyuan.search.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.search.infrastructure.ItemIndexStore;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * OpenSearch 磁盘与写入块巡检（worker，每分钟；变更 iteration-5 #304）：OpenSearch 自身没有指标进 Prometheus（Alloy 只抓 web / worker），
 * 查 /_cat/allocation 与 /_cluster/state/blocks 转成 gauge，不多起一个 exporter 容器。查询失败上报 -1，不告警（shop-opensearch-down 负责）。
 * 同一 worker 实例才有最新值：告警取 max，多 worker 时拿锁的实例上报，其余保持 -1 或旧值，不影响判定方向。
 */
@Component
@Profile("worker")
class SearchClusterProbeJob {

    static final String JOB = "search.cluster-probe";

    private final ItemIndexStore store;
    private final SearchMetrics metrics;
    private final JobHeartbeat heartbeat;

    SearchClusterProbeJob(ItemIndexStore store, SearchMetrics metrics, JobHeartbeat heartbeat) {
        this.store = store;
        this.metrics = metrics;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "30 * * * * *")
    @SchedulerLock(name = JOB, lockAtMostFor = "PT2M")
    public void run() {
        metrics.clusterProbe(store.diskUsedPercent(), store.writeBlocked());
        heartbeat.success(JOB);
    }
}
