package com.yuanyuan.common.config;

/**
 * 功能开关（feature_flag 表，本地缓存 30 秒；“工程与交付规范”§8）。实现在平台配置模块 platform-config。
 * 开关不存在时视为关闭。
 */
public interface FeatureFlags {

    boolean isOn(String key, FlagContext context);

    default boolean isOn(String key) {
        return isOn(key, FlagContext.empty());
    }
}
