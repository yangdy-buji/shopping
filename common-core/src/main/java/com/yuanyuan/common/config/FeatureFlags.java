package com.yuanyuan.common.config;

import java.time.Instant;
import java.util.Optional;

/**
 * 功能开关（feature_flag 表，本地缓存 30 秒；“工程与交付规范”§8）。实现在平台配置模块 platform-config。
 * 开关不存在时视为关闭。
 */
public interface FeatureFlags {

    boolean isOn(String key, FlagContext context);

    default boolean isOn(String key) {
        return isOn(key, FlagContext.empty());
    }

    /** 开着的开关最近一次被改的时间（含从关改开；同样受 30 秒缓存影响）；关着、不存在或实现不提供时为空。 */
    default Optional<Instant> enabledSince(String key) {
        return Optional.empty();
    }

    /** 开关最近一次被改的时间，不论现在开着关着（关着时就是不早于它被关掉的时间）；不存在或实现不提供时为空。 */
    default Optional<Instant> changedAt(String key) {
        return Optional.empty();
    }
}
