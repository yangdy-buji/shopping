package com.yuanyuan.app.ops;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.HealthContributor;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.ReactiveHealthContributor;
import org.springframework.boot.health.contributor.ReactiveHealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.health.registry.ReactiveHealthContributorRegistry;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * 依赖健康指标 {@code shop_dependency_up{component}}（1 = UP，0 = 其他状态或检查异常，-1 = 本角色未注册该健康检查）：
 * 把 actuator 的 MySQL（db）、Redis（redis，Lettuce 下注册在响应式注册表）、OpenSearch（opensearch）健康检查转成指标，告警不依赖环境专有的导出器
 * （迭代 4 设计变更 #62）。抓取时检查、15 秒内复用结果，避免每次抓取都打依赖。
 */
@Component
@Profile({"web", "worker"})
class DependencyHealthMetrics {

    private static final Logger log = LoggerFactory.getLogger(DependencyHealthMetrics.class);
    static final List<String> COMPONENTS = List.of("db", "redis", "opensearch");
    static final Duration CACHE = Duration.ofSeconds(15);

    private final HealthContributorRegistry contributors;
    private final ObjectProvider<ReactiveHealthContributorRegistry> reactive;
    private final Clock clock;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    record Cached(double value, Instant at) {}

    DependencyHealthMetrics(
            HealthContributorRegistry contributors,
            ObjectProvider<ReactiveHealthContributorRegistry> reactive,
            Clock clock,
            MeterRegistry registry) {
        this.contributors = contributors;
        this.reactive = reactive;
        this.clock = clock;
        for (String c : COMPONENTS) {
            Gauge.builder("shop_dependency_up", this, m -> m.value(c))
                    .tag("component", c)
                    .description("1 when the dependency health check is UP")
                    .register(registry);
        }
    }

    double value(String component) {
        Instant now = clock.instant();
        Cached c = cache.get(component);
        if (c != null && Duration.between(c.at(), now).compareTo(CACHE) < 0) {
            return c.value();
        }
        double v = check(component);
        cache.put(component, new Cached(v, now));
        return v;
    }

    private double check(String component) {
        HealthContributor contributor = contributors.getContributor(component);
        if (contributor == null) {
            ReactiveHealthContributorRegistry r = reactive.getIfAvailable();
            ReactiveHealthContributor rc = r == null ? null : r.getContributor(component);
            if (rc instanceof ReactiveHealthIndicator ri) {
                contributor = ri.asHealthContributor();
            }
        }
        if (!(contributor instanceof HealthIndicator indicator)) {
            return -1;
        }
        try {
            return Status.UP.equals(indicator.health(false).getStatus()) ? 1 : 0;
        } catch (RuntimeException e) {
            log.warn("health check failed: component={}, error={}", component, e.toString());
            return 0;
        }
    }
}
