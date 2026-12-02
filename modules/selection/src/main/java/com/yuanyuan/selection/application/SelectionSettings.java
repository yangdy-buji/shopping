package com.yuanyuan.selection.application;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteContext;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import org.springframework.stereotype.Component;

/** 智能选品的开关与参数（feature_flag、sys_config；平台 SPI 计划 X1 步骤 9）。 */
@Component
public class SelectionSettings {

    public static final String FLAG = "selection.enabled";
    public static final String WEBSEARCH_FLAG = "selection.source.websearch";
    public static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    static final int MAX_QUERIES = 10;

    private final FeatureFlags flags;
    private final SysConfig config;
    private final Clock clock;

    SelectionSettings(FeatureFlags flags, SysConfig config, Clock clock) {
        this.flags = flags;
        this.config = config;
        this.clock = clock;
    }

    public boolean enabled() {
        return flags.isOn(FLAG);
    }

    public boolean websearchEnabled() {
        return flags.isOn(WEBSEARCH_FLAG);
    }

    /** 网页搜索的检索式（每行一条，去空行，最多 10 条）。 */
    public List<String> websearchQueries() {
        return Arrays.stream(config.getString("selection.websearch.queries", "").split("\\R"))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .limit(MAX_QUERIES)
                .toList();
    }

    public int websearchMaxSearches() {
        return Math.max(1, Math.min(20, config.getInt("selection.websearch.max-searches", 3)));
    }

    public String websearchModelTier() {
        String t = config.getString("selection.websearch.model-tier", "LIGHT")
                .strip()
                .toUpperCase();
        return t.equals("STANDARD") ? "STANDARD" : "LIGHT";
    }

    public int retentionDays() {
        return Math.max(1, config.getInt("selection.signal.retention-days", 90));
    }

    public int verifyMaxKeywords() {
        return Math.max(0, Math.min(50, config.getInt("selection.verify.max-keywords", 10)));
    }

    /** 今天（业务日，洛杉矶）。 */
    public LocalDate today() {
        return LocalDate.now(clock.withZone(BUSINESS_ZONE));
    }

    public Clock clock() {
        return clock;
    }
}
