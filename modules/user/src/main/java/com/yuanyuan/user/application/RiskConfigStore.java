package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.user.api.RiskApi.RiskScene;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.VelocityRules;
import com.yuanyuan.user.domain.VelocityRules.Rule;
import com.yuanyuan.user.infrastructure.RiskConfigMapper;
import com.yuanyuan.user.infrastructure.RiskConfigRow;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 风控阈值（risk_config）：整表读入本地缓存，30 秒过期；本实例更新后立即失效，其他实例（web / worker 多进程）最迟 30 秒生效。
 * 表中无记录的键用代码默认值。
 */
@Component
class RiskConfigStore {

    static final String TIMEOUT_KEY = "assess.timeout-ms";
    static final int DEFAULT_TIMEOUT_MS = 150;
    static final Duration TTL = Duration.ofSeconds(30);
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    record Snapshot(Map<String, RiskConfigRow> rows, long loadedAt) {}

    private final RiskConfigMapper mapper;
    private final JsonMapper json;
    private final Clock clock;
    private volatile Snapshot snapshot;

    RiskConfigStore(RiskConfigMapper mapper, JsonMapper json, Clock clock) {
        this.mapper = mapper;
        this.json = json;
        this.clock = clock;
    }

    /** 已登记的键，顺序即后台展示顺序。 */
    static List<String> keys() {
        List<String> keys = new java.util.ArrayList<>();
        for (RiskScene s : RiskScene.values()) {
            keys.add(VelocityRules.configKey(s));
        }
        keys.add(TIMEOUT_KEY);
        return keys;
    }

    List<Rule> rules(RiskScene scene) {
        RiskConfigRow row = rows().get(VelocityRules.configKey(scene));
        if (row == null) {
            return VelocityRules.DEFAULTS.get(scene);
        }
        try {
            return VelocityRules.parse(json.readValue(row.configValue, MAP));
        } catch (RuntimeException e) {
            // 写入时已校验；人工改库写坏时回退默认值，不阻断判定
            return VelocityRules.DEFAULTS.get(scene);
        }
    }

    /** 超时阈值；读配置失败（库不可用）时用默认值，保证超时降级本身不依赖库。 */
    Duration timeout() {
        try {
            RiskConfigRow row = rows().get(TIMEOUT_KEY);
            if (row == null) {
                return Duration.ofMillis(DEFAULT_TIMEOUT_MS);
            }
            return Duration.ofMillis(timeoutMs(json.readValue(row.configValue, MAP)));
        } catch (RuntimeException e) {
            return Duration.ofMillis(DEFAULT_TIMEOUT_MS);
        }
    }

    /** 当前值（含默认值标记），供后台展示。 */
    Map<String, Object> value(String key, RiskConfigRow row) {
        if (row != null) {
            return json.readValue(row.configValue, MAP);
        }
        return defaultValue(key);
    }

    static Map<String, Object> defaultValue(String key) {
        if (TIMEOUT_KEY.equals(key)) {
            return Map.of("value", DEFAULT_TIMEOUT_MS);
        }
        return VelocityRules.toConfig(VelocityRules.DEFAULTS.get(scene(key)));
    }

    /** 校验并规范化写入值；未登记的键或格式不对抛 RISK_CONFIG_INVALID。 */
    static Map<String, Object> validate(String key, Map<String, Object> value) {
        if (key == null || !keys().contains(key)) {
            throw new BizException(UserError.RISK_CONFIG_INVALID);
        }
        try {
            if (TIMEOUT_KEY.equals(key)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("value", timeoutMs(value));
                return m;
            }
            return VelocityRules.toConfig(VelocityRules.parse(value));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new BizException(UserError.RISK_CONFIG_INVALID, e.getMessage() == null ? null : e.getMessage());
        }
    }

    private static int timeoutMs(Map<String, Object> value) {
        if (value != null && value.get("value") instanceof Number n) {
            long v = n.longValue();
            if (v == n.doubleValue() && v >= 10 && v <= 2000) {
                return (int) v;
            }
        }
        throw new IllegalArgumentException("value must be an integer between 10 and 2000");
    }

    private static RiskScene scene(String key) {
        return RiskScene.valueOf(key.substring("velocity.".length()));
    }

    Map<String, RiskConfigRow> rows() {
        Snapshot s = snapshot;
        long now = clock.millis();
        if (s == null || now - s.loadedAt() >= TTL.toMillis()) {
            Map<String, RiskConfigRow> m = new LinkedHashMap<>();
            for (RiskConfigRow r : mapper.selectList(null)) {
                m.put(r.configKey, r);
            }
            s = new Snapshot(Map.copyOf(m), now);
            snapshot = s;
        }
        return s.rows();
    }

    void invalidate() {
        snapshot = null;
    }
}
