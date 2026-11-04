package com.yuanyuan.search.application;

import com.yuanyuan.search.infrastructure.OpenSearchBreaker;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 搜索降级指标（告警 shop-search-degraded）：shop_search_breaker_state、shop_search_degraded_total{reason}。 */
@Component
public class SearchMetrics {

    static final String UNAVAILABLE = "unavailable";
    static final String FORCED = "forced";

    private final MeterRegistry registry;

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
    }

    static SearchMetrics noop() {
        return new SearchMetrics((MeterRegistry) null, null);
    }

    /** 一次买家搜索走了 MySQL 降级。 */
    void degraded(String reason) {
        if (registry != null) {
            registry.counter("shop.search.degraded", "reason", reason).increment();
        }
    }
}
