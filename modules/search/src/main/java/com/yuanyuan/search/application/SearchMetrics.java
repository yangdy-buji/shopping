package com.yuanyuan.search.application;

import com.yuanyuan.search.infrastructure.OpenSearchBreaker;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 搜索指标：降级（告警 shop-search-degraded）shop_search_breaker_state、shop_search_degraded_total{reason}；
 * 索引写失败（shop-search-index-write-failed）shop_search_index_write_failed_total{op}，预注册为 0；
 * 集群巡检（worker，shop-opensearch-disk、shop-opensearch-write-blocked）shop_search_disk_used_percent、shop_search_write_blocked，
 * 未巡检或查询失败为 -1（变更 iteration-5 #304）。
 */
@Component
public class SearchMetrics {

    static final String UNAVAILABLE = "unavailable";
    static final String FORCED = "forced";

    static final String WRITE_INCREMENTAL = "incremental";
    static final String WRITE_REBUILD = "rebuild";

    private final MeterRegistry registry;
    private final AtomicInteger diskUsedPercent = new AtomicInteger(-1);
    private final AtomicInteger writeBlocked = new AtomicInteger(-1);

    @Autowired
    SearchMetrics(ObjectProvider<MeterRegistry> registry, OpenSearchBreaker breaker) {
        this(registry.getIfAvailable(), breaker);
    }

    SearchMetrics(MeterRegistry registry, OpenSearchBreaker breaker) {
        this.registry = registry;
        if (registry != null && breaker != null) {
            Gauge.builder("shop.search.breaker.state", breaker, OpenSearchBreaker::stateCode)
                    .description("OpenSearch query circuit breaker: 0 closed, 1 half-open, 2 open")
                    .register(registry);
        }
        if (registry != null) {
            registry.counter("shop.search.index.write.failed", "op", WRITE_INCREMENTAL);
            registry.counter("shop.search.index.write.failed", "op", WRITE_REBUILD);
            Gauge.builder("shop.search.disk.used.percent", diskUsedPercent, AtomicInteger::get)
                    .description("Highest disk usage among OpenSearch data nodes; -1 unknown")
                    .register(registry);
            Gauge.builder("shop.search.write.blocked", writeBlocked, AtomicInteger::get)
                    .description("OpenSearch has an active write block (disk flood stage): 1 yes, 0 no, -1 unknown")
                    .register(registry);
        }
    }

    static SearchMetrics noop() {
        return new SearchMetrics((MeterRegistry) null, null);
    }

    /** 索引写入失败（事件保持未完成由补投重试；全量重建下次再来）。 */
    void indexWriteFailed(String op) {
        if (registry != null) {
            registry.counter("shop.search.index.write.failed", "op", op).increment();
        }
    }

    /** 集群巡检结果；查询失败传 -1。 */
    void clusterProbe(int diskPercent, int blocked) {
        diskUsedPercent.set(diskPercent);
        writeBlocked.set(blocked);
    }

    /** 一次买家搜索走了 MySQL 降级。 */
    void degraded(String reason) {
        if (registry != null) {
            registry.counter("shop.search.degraded", "reason", reason).increment();
        }
    }
}
