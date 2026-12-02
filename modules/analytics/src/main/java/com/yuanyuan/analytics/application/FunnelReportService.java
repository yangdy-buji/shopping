package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.api.TrafficReportApi.FunnelStep;
import com.yuanyuan.analytics.api.TrafficReportApi.FunnelView;
import com.yuanyuan.analytics.domain.FunnelEvents;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.analytics.AnalyticsCapability;
import com.yuanyuan.spi.analytics.AnalyticsSinkProvider;
import com.yuanyuan.spi.analytics.FunnelQuery;
import com.yuanyuan.spi.analytics.FunnelResult;
import com.yuanyuan.spi.runtime.SpiInvoker;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 后台漏斗卡片（平台 SPI 计划 K3 步骤 5 留给 K2）：开关 {@code analytics.posthog} 打开、接入包声明 FUNNEL_QUERY 时经漏斗端口查询 8 步
 * （{@link FunnelEvents#FUNNEL_STEPS}，业务日 America/Los_Angeles），结果缓存在 Redis {@code ana:funnel:<from>:<to>}（
 * {@code analytics.posthog.funnel-cache}，默认 1 小时；卡写「每天拉一次」，改短是为了当天数据能看到）。未打开、没有提供方或查询失败时
 * {@code connected = false}（页面显示「未接入」），失败只告警。
 */
@Component
class FunnelReportService {

    static final String CACHE_KEY = "ana:funnel:";

    private static final Logger log = LoggerFactory.getLogger(FunnelReportService.class);

    private final ServerEventService events;
    private final SpiInvoker spi;
    private final SysConfig config;
    private final StringRedisTemplate redis;
    private final String siteIdentity;

    FunnelReportService(
            ServerEventService events,
            SpiInvoker spi,
            SysConfig config,
            StringRedisTemplate redis,
            @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity) {
        this.events = events;
        this.spi = spi;
        this.config = config;
        this.redis = redis;
        this.siteIdentity = siteIdentity;
    }

    FunnelView funnel(LocalDate from, LocalDate to) {
        if (!events.enabled()) {
            return new FunnelView(false, List.of());
        }
        String key = CACHE_KEY + from + ":" + to;
        Optional<List<FunnelStep>> cached = readCache(key);
        if (cached.isPresent()) {
            return new FunnelView(true, cached.get());
        }
        try {
            BizContext biz = BizContext.of(siteIdentity);
            boolean supported = spi.provider(AnalyticsSinkProvider.class, biz)
                    .call(p -> p.descriptor().declares(AnalyticsCapability.FUNNEL_QUERY.name()));
            if (!supported) {
                return new FunnelView(false, List.of());
            }
            FunnelQuery q = new FunnelQuery(
                    FunnelEvents.FUNNEL_STEPS,
                    from,
                    to,
                    SiteContext.businessZone().getId());
            FunnelResult r = spi.provider(AnalyticsSinkProvider.class, biz)
                    .call((p, c) -> p.funnels().orElseThrow().funnel(c, q));
            List<FunnelStep> steps = r.steps().stream()
                    .map(s -> new FunnelStep(s.event(), s.count()))
                    .toList();
            writeCache(key, steps);
            return new FunnelView(true, steps);
        } catch (RuntimeException e) {
            log.warn("funnel query failed: {}", e.getMessage());
            return new FunnelView(false, List.of());
        }
    }

    private Optional<List<FunnelStep>> readCache(String key) {
        try {
            String v = redis.opsForValue().get(key);
            if (v == null || v.isBlank()) {
                return Optional.empty();
            }
            List<FunnelStep> steps = new java.util.ArrayList<>();
            for (String part : v.split(",")) {
                int i = part.lastIndexOf('=');
                steps.add(new FunnelStep(part.substring(0, i), Long.parseLong(part.substring(i + 1))));
            }
            return Optional.of(steps);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private void writeCache(String key, List<FunnelStep> steps) {
        Duration ttl = config.getDuration("analytics.posthog.funnel-cache", Duration.ofHours(1));
        if (ttl.isZero() || ttl.isNegative()) {
            return;
        }
        try {
            StringBuilder sb = new StringBuilder();
            for (FunnelStep s : steps) {
                if (!sb.isEmpty()) {
                    sb.append(',');
                }
                sb.append(s.step()).append('=').append(s.count());
            }
            redis.opsForValue().set(key, sb.toString(), ttl);
        } catch (RuntimeException e) {
            log.debug("funnel cache not written: {}", e.getClass().getSimpleName());
        }
    }
}
