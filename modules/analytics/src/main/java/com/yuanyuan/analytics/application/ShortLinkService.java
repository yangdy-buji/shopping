package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.api.AnalyticsError;
import com.yuanyuan.analytics.api.ShortLinkAdminApi;
import com.yuanyuan.analytics.api.ShortLinkApi;
import com.yuanyuan.analytics.domain.ShortLinks;
import com.yuanyuan.analytics.domain.SourceClassifier;
import com.yuanyuan.analytics.infrastructure.AnalyticsRepository;
import com.yuanyuan.analytics.infrastructure.AnalyticsRepository.ShortLinkRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 短链：创建（目标白名单、码随机生成冲突重试）、停用、列表；跳转解析（Redis 缓存 {@code ana:sl:<code>} 10 分钟，停用时删缓存；Redis 不可用时直接读库）；
 * 点击交给 {@link ClickRecorder} 异步累加。
 */
@Service
class ShortLinkService implements ShortLinkApi, ShortLinkAdminApi {

    private static final Logger log = LoggerFactory.getLogger(ShortLinkService.class);
    static final Duration CACHE_TTL = Duration.ofMinutes(10);
    /** 不存在或已停用的码缓存为该值（短 TTL），避免扫码攻击反复打库。 */
    private static final String MISSING = "-";

    private static final Duration MISSING_TTL = Duration.ofMinutes(1);
    private static final int CODE_ATTEMPTS = 5;

    private final AnalyticsRepository repo;
    private final AnalyticsSettings settings;
    private final StringRedisTemplate redis;
    private final IdGenerator ids;
    private final ClickRecorder clicks;
    private final JsonMapper json;
    private final Clock clock;

    ShortLinkService(
            AnalyticsRepository repo,
            AnalyticsSettings settings,
            StringRedisTemplate redis,
            IdGenerator ids,
            ClickRecorder clicks,
            JsonMapper json,
            Clock clock) {
        this.repo = repo;
        this.settings = settings;
        this.redis = redis;
        this.ids = ids;
        this.clicks = clicks;
        this.json = json;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 跳转

    @Override
    public Optional<ShortLinkTarget> resolve(String code) {
        if (!ShortLinks.validCode(code)) {
            return Optional.empty();
        }
        String cached = cacheGet(code);
        if (cached != null) {
            if (MISSING.equals(cached)) {
                return Optional.empty();
            }
            int bar = cached.indexOf('|');
            if (bar > 0) {
                return Optional.of(
                        new ShortLinkTarget(Long.parseLong(cached.substring(0, bar)), code, cached.substring(bar + 1)));
            }
        }
        Optional<ShortLinkTarget> target = repo.shortLinkByCode(code)
                .filter(r -> "ACTIVE".equals(r.status()))
                .map(r -> new ShortLinkTarget(r.id(), r.code(), resolved(r)));
        cachePut(
                code,
                target.map(t -> t.shortLinkId() + "|" + t.targetUrl()).orElse(MISSING),
                target.isPresent() ? CACHE_TTL : MISSING_TTL);
        return target;
    }

    @Override
    public void recordClick(String code, String userAgent, Instant at) {
        resolve(code).ifPresent(t -> clicks.submit(t.shortLinkId(), userAgent, at));
    }

    @Override
    public String homeUrl() {
        return settings.homeUrl();
    }

    /** 触点的 utm_id 关联短链（含已停用的）。 */
    Optional<Long> idOf(String code) {
        return repo.shortLinkByCode(code).map(ShortLinkRow::id);
    }

    // ---------------------------------------------------------------- 管理

    @Override
    @Transactional
    public ShortLinkView create(CreateShortLinkCommand cmd) {
        String target = cmd.targetUrl() == null ? null : cmd.targetUrl().strip();
        if (!ShortLinks.targetAllowed(target, settings.buyerBaseUrl())) {
            throw new BizException(AnalyticsError.ANA_TARGET_NOT_ALLOWED);
        }
        Map<String, String> utm = new LinkedHashMap<>();
        putUtm(utm, "utm_source", cmd.utmSource(), SourceClassifier.SOURCE_MAX);
        putUtm(utm, "utm_medium", cmd.utmMedium(), SourceClassifier.MEDIUM_MAX);
        putUtm(utm, "utm_campaign", cmd.utmCampaign(), SourceClassifier.CAMPAIGN_MAX);
        putUtm(utm, "utm_content", cmd.utmContent(), SourceClassifier.CONTENT_MAX);
        String utmJson = utm.isEmpty() ? null : json.writeValueAsString(utm);
        long id = ids.nextId();
        var now = TouchpointService.utc(clock.instant());
        for (int i = 0; i < CODE_ATTEMPTS; i++) {
            String code = ShortLinks.newCode();
            if (repo.insertShortLink(
                    id, code, target, utmJson, cmd.variantId(), cmd.campaignId(), cmd.createdBy(), now)) {
                cacheDelete(code);
                return view(repo.shortLinkById(id).orElseThrow());
            }
        }
        throw new IllegalStateException("short link code collisions exhausted");
    }

    @Override
    @Transactional(readOnly = true)
    public List<ShortLinkView> list(int limit) {
        int n = limit <= 0 ? 100 : Math.min(limit, 500);
        return repo.recentShortLinks(n).stream().map(this::view).toList();
    }

    @Override
    @Transactional
    public ShortLinkView disable(long id) {
        ShortLinkRow r =
                repo.shortLinkById(id).orElseThrow(() -> new BizException(AnalyticsError.ANA_SHORT_LINK_NOT_FOUND));
        repo.disableShortLink(id, TouchpointService.utc(clock.instant()));
        cacheDelete(r.code());
        return view(repo.shortLinkById(id).orElseThrow());
    }

    // ---------------------------------------------------------------- 工具

    private ShortLinkView view(ShortLinkRow r) {
        Map<String, String> utm = utm(r);
        return new ShortLinkView(
                r.id(),
                r.code(),
                settings.shortUrl(r.code()),
                r.targetUrl(),
                resolved(r),
                utm.get("utm_source"),
                utm.get("utm_medium"),
                utm.get("utm_campaign"),
                utm.get("utm_content"),
                r.variantId(),
                r.campaignId(),
                r.status(),
                r.clicks(),
                r.botClicks(),
                r.createdBy(),
                r.createdAt().toInstant(ZoneOffset.UTC));
    }

    private String resolved(ShortLinkRow r) {
        return ShortLinks.resolvedUrl(r.targetUrl(), utm(r), r.code());
    }

    private Map<String, String> utm(ShortLinkRow r) {
        if (r.utmJson() == null || r.utmJson().isBlank()) {
            return Map.of();
        }
        return json.readValue(r.utmJson(), new TypeReference<LinkedHashMap<String, String>>() {});
    }

    private static void putUtm(Map<String, String> utm, String key, String value, int max) {
        String v = SourceClassifier.utm(value, max);
        if (v != null) {
            utm.put(key, v);
        }
    }

    private String cacheGet(String code) {
        try {
            return redis.opsForValue().get(key(code));
        } catch (RuntimeException e) {
            log.warn("short link cache read failed: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private void cachePut(String code, String value, Duration ttl) {
        try {
            redis.opsForValue().set(key(code), value, ttl);
        } catch (RuntimeException e) {
            log.warn("short link cache write failed: {}", e.getClass().getSimpleName());
        }
    }

    private void cacheDelete(String code) {
        try {
            redis.delete(key(code));
        } catch (RuntimeException e) {
            log.warn("short link cache evict failed: {}", e.getClass().getSimpleName());
        }
    }

    private static String key(String code) {
        return "ana:sl:" + code;
    }
}
