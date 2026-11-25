package com.yuanyuan.config.application;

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

/** 功能开关判定：全表加载到进程内，30 秒刷新（“工程与交付规范”§8）；开关不存在或规则无法解析时视为关闭。 */
@Service
public class DbFeatureFlags implements FeatureFlags {

    private static final Logger log = LoggerFactory.getLogger(DbFeatureFlags.class);
    static final Duration TTL = Duration.ofSeconds(30);

    private final RefreshingSnapshot<Snapshot> snapshot;
    private final String env;

    @Autowired
    public DbFeatureFlags(FeatureFlagMapper mapper, JsonMapper json, @Value("${shop.env:local}") String env) {
        this(mapper, json, env, Clock.systemUTC());
    }

    DbFeatureFlags(FeatureFlagMapper mapper, JsonMapper json, String env, Clock clock) {
        this.env = env;
        this.snapshot =
                new RefreshingSnapshot<>(() -> load(mapper, json), TTL, clock, new Snapshot(Map.of(), Map.of()));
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

    public void invalidate() {
        snapshot.invalidate();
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
