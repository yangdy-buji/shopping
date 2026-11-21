package com.yuanyuan.selection.application;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import org.springframework.stereotype.Component;

/** 一键上架的开关与参数（平台 SPI 计划 X3；V202612229364）。 */
@Component
public class ListingSettings {

    public static final String FLAG = "selection.listing";

    private final FeatureFlags flags;
    private final SysConfig config;

    ListingSettings(FeatureFlags flags, SysConfig config) {
        this.flags = flags;
        this.config = config;
    }

    /** 一键上架开关（另需总开关 selection.enabled）。 */
    public boolean enabled() {
        return flags.isOn(FLAG);
    }

    /** 可重试错误的自动重试次数。 */
    public int maxAutoRetries() {
        return Math.max(0, Math.min(20, config.getInt("selection.listing.max-auto-retries", 6)));
    }

    /** 观察多少天后重新出现在今日推荐。 */
    public int watchDays() {
        return Math.max(1, config.getInt("selection.watch-days", 7));
    }
}
