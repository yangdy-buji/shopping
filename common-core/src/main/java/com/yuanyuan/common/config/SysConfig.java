package com.yuanyuan.common.config;

import java.time.Duration;
import java.util.Optional;

/**
 * 运行时可调参数（sys_config 表，带本地缓存，管理后台可改并记审计）。实现在平台配置模块 platform-config。
 * 参数键用小写点分，如 trade.payment-timeout；读取时总是给出代码默认值，表中无记录时使用默认值。
 */
public interface SysConfig {

    Optional<String> get(String key);

    default String getString(String key, String defaultValue) {
        return get(key).orElse(defaultValue);
    }

    default int getInt(String key, int defaultValue) {
        return get(key).map(String::trim).map(Integer::parseInt).orElse(defaultValue);
    }

    default long getLong(String key, long defaultValue) {
        return get(key).map(String::trim).map(Long::parseLong).orElse(defaultValue);
    }

    default boolean getBoolean(String key, boolean defaultValue) {
        return get(key).map(String::trim).map(Boolean::parseBoolean).orElse(defaultValue);
    }

    /** ISO-8601 时长（PT15M）或 Spring 简写（15m、7d）。 */
    default Duration getDuration(String key, Duration defaultValue) {
        return get(key).map(String::trim).map(DurationParser::parse).orElse(defaultValue);
    }
}
