package com.yuanyuan.agent.api;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 动作支持的限额键（策略 {@code limits} JSON 的键只能取这里列出的）。
 *
 * @param keys 限额键 → 类型，如 {@code perDay → COUNT_PER_DAY}
 */
public record LimitSpec(Map<String, LimitKind> keys) {

    public LimitSpec {
        keys = keys == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(keys));
    }

    public static LimitSpec none() {
        return new LimitSpec(Map.of());
    }
}
