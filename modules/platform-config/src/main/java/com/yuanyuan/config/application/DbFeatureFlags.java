package com.yuanyuan.config.application;

import com.yuanyuan.common.cache.LocalCacheInvalidation;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.FlagContext;
import com.yuanyuan.config.domain.FlagRule;
import com.yuanyuan.config.infrastructure.FeatureFlagMapper;
import com.yuanyuan.config.infrastructure.FeatureFlagRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * 功能开关判定：全表加载到进程内，30 秒刷新（“工程与交付规范”§8）；开关不存在或规则无法解析时视为关闭。
 *
 * <p>多实例：后台保存后经 {@link LocalCacheInvalidation} 广播（主题 {@link #TOPIC}），各实例收到即失效本实例快照；广播丢失时退回 30 秒刷新
 * （review 2026-12-19 P-04）。
 */
@Service
public class DbFeatureFlags implements FeatureFlags {

    private static final Logger log = LoggerFactory.getLogger(DbFeatureFlags.class);
    static final Duration TTL = Duration.ofSeconds(30);

    /** 失效广播主题（Redis 频道 shop:cache-evict:feature-flag）。 */
    static final String TOPIC = "feature-flag";

    private final RefreshingSnapshot<Snapshot> snapshot;
    private final String env;
    private final LocalCacheInvalidation invalidation;

    @Autowired
    public DbFeatureFlags(
            FeatureFlagMapper mapper,
            JsonMapper json,
            @Value("${shop.env:local}") String env,
            LocalCacheInvalidation invalidation) {
        this(mapper, json, env, Clock.systemUTC(), invalidation);
    }

    DbFeatureFlags(FeatureFlagMapper mapper, JsonMapper json, String env, Clock clock) {
        this(mapper, json, env, clock, null);
    }

    DbFeatureFlags(
            FeatureFlagMapper mapper, JsonMapper json, String env, Clock clock, LocalCacheInvalidation invalidation) {
        this.env = env;
        this.snapshot =
                new RefreshingSnapshot<>(() -> load(mapper, json), TTL, clock, new Snapshot(Map.of(), Map.of()));
        this.invalidation = invalidation;
        if (invalidation != null) {
            invalidation.subscribe(TOPIC, payload -> snapshot.invalidate());
        }
    }

    @Override
    public boolean isOn(String key, FlagContext context) {
        Enabled e = snapshot.get().enabled().get(key);
        return e != null && e.rule().matches(key, env, context == null ? FlagContext.empty() : context);
    }

    @Override
    public Optional<Instant> enabledSince(String key) {
        return Optional.ofNullable(snapshot.get().enabled().get(key)).map(Enabled::since);
    }

    @Override
    public Optional<Instant> changedAt(String key) {
        return Optional.ofNullable(snapshot.get().changed().get(key));
    }

    private record Enabled(FlagRule rule, Instant since) {}

    /** @param changed 所有开关（含关着的）的 updated_at */
    private record Snapshot(Map<String, Enabled> enabled, Map<String, Instant> changed) {}

    /** 只失效本实例的快照（下一次读取重载）；不广播。 */
    public void invalidate() {
        snapshot.invalidate();
    }

    /** 管理后台修改后调用：本实例立即失效，并广播给其他实例（发布失败只记日志，其他实例最迟 30 秒刷新）。 */
    public void invalidateEverywhere() {
        snapshot.invalidate();
        if (invalidation != null) {
            invalidation.broadcast(TOPIC, RefreshingSnapshot.INVALIDATE_ALL);
        }
    }

    private static Snapshot load(FeatureFlagMapper mapper, JsonMapper json) {
        Map<String, Enabled> enabled = new HashMap<>();
        Map<String, Instant> changed = new HashMap<>();
        for (FeatureFlagRow row : mapper.selectList(null)) {
            Instant updatedAt = row.updatedAt == null ? null : row.updatedAt.toInstant(ZoneOffset.UTC);
            if (updatedAt != null) {
                changed.put(row.flagKey, updatedAt);
            }
            if (!Boolean.TRUE.equals(row.enabled)) {
                continue;
            }
            try {
                FlagRule rule = row.rules == null || row.rules.isBlank()
                        ? FlagRule.ALL
                        : json.readValue(row.rules, FlagRule.class);
                enabled.put(row.flagKey, new Enabled(rule, updatedAt));
            } catch (RuntimeException e) {
                log.error("invalid feature flag rules, treat as off: key={}", row.flagKey, e);
            }
        }
        return new Snapshot(Map.copyOf(enabled), Map.copyOf(changed));
    }
}
