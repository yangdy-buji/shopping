package com.yuanyuan.config.application;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.FlagContext;
import com.yuanyuan.config.domain.FlagRule;
import com.yuanyuan.config.infrastructure.FeatureFlagMapper;
import com.yuanyuan.config.infrastructure.FeatureFlagRow;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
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

    private final RefreshingSnapshot<Map<String, FlagRule>> snapshot;
    private final String env;

    @Autowired
    public DbFeatureFlags(FeatureFlagMapper mapper, JsonMapper json, @Value("${shop.env:local}") String env) {
        this(mapper, json, env, Clock.systemUTC());
    }

    DbFeatureFlags(FeatureFlagMapper mapper, JsonMapper json, String env, Clock clock) {
        this.env = env;
        this.snapshot = new RefreshingSnapshot<>(() -> load(mapper, json), TTL, clock, Map.of());
    }

    @Override
    public boolean isOn(String key, FlagContext context) {
        FlagRule rule = snapshot.get().get(key);
        return rule != null && rule.matches(key, env, context == null ? FlagContext.empty() : context);
    }

    public void invalidate() {
        snapshot.invalidate();
    }

    private static Map<String, FlagRule> load(FeatureFlagMapper mapper, JsonMapper json) {
        Map<String, FlagRule> enabled = new HashMap<>();
        for (FeatureFlagRow row : mapper.selectList(null)) {
            if (!Boolean.TRUE.equals(row.enabled)) {
                continue;
            }
            try {
                enabled.put(
                        row.flagKey,
                        row.rules == null || row.rules.isBlank()
                                ? FlagRule.ALL
                                : json.readValue(row.rules, FlagRule.class));
            } catch (RuntimeException e) {
                log.error("invalid feature flag rules, treat as off: key={}", row.flagKey, e);
            }
        }
        return Map.copyOf(enabled);
    }
}
