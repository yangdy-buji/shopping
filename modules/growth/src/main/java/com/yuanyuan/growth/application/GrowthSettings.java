package com.yuanyuan.growth.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.growth.api.GrowthError;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 引流的开关与参数（平台 SPI 计划 G2 步骤 9）：feature_flag {@code growth.enabled}、{@code growth.ai-creative}（默认关）；
 * sys_config {@code growth.stock.min-for-post}（20）、{@code growth.schedule.min-gap}（PT2H）、{@code growth.account.warmup-days}（21）。
 * 出图：{@code shop.buyer-web.internal-url}（买家站内网地址，与内容发布失效共用）与 {@code shop.growth.render-key}（环境变量 GROWTH_RENDER_KEY，
 * 部署脚本生成，与买家站共享），任一为空则出图不可用。
 */
@Component
public class GrowthSettings {

    private static final Logger log = LoggerFactory.getLogger(GrowthSettings.class);

    public static final String FLAG = "growth.enabled";
    public static final String AI_FLAG = "growth.ai-creative";

    private final FeatureFlags flags;
    private final SysConfig config;
    private final String buyerBaseUrl;
    private final String buyerInternalUrl;
    private final String renderKey;

    GrowthSettings(
            FeatureFlags flags,
            SysConfig config,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl,
            @Value("${shop.buyer-web.internal-url:}") String buyerInternalUrl,
            @Value("${shop.growth.render-key:}") String renderKey) {
        this.flags = flags;
        this.config = config;
        this.buyerBaseUrl = stripSlash(buyerBaseUrl);
        this.buyerInternalUrl = stripSlash(buyerInternalUrl);
        this.renderKey = renderKey == null ? "" : renderKey.strip();
    }

    public boolean enabled() {
        return flags.isOn(FLAG);
    }

    /** 写操作前调用：总开关关闭时 GRW_DISABLED。 */
    public void requireEnabled() {
        if (!enabled()) {
            throw new BizException(GrowthError.GRW_DISABLED);
        }
    }

    public boolean aiCreative() {
        return flags.isOn(AI_FLAG);
    }

    public int minStockForPost() {
        return Math.max(0, config.getInt("growth.stock.min-for-post", 20));
    }

    public Duration scheduleMinGap() {
        String raw = config.getString("growth.schedule.min-gap", "PT2H");
        try {
            Duration d = Duration.parse(raw.strip());
            return d.isNegative() ? Duration.ofHours(2) : d;
        } catch (DateTimeParseException e) {
            log.warn("growth.schedule.min-gap 不是 ISO-8601 时长，按 PT2H");
            return Duration.ofHours(2);
        }
    }

    public int warmupDays() {
        return Math.max(0, config.getInt("growth.account.warmup-days", 21));
    }

    /** 买家站对外根地址（落地页与短链目标）。 */
    public String buyerBaseUrl() {
        return buyerBaseUrl;
    }

    public String buyerInternalUrl() {
        return buyerInternalUrl;
    }

    public String renderKey() {
        return renderKey;
    }

    public boolean renderConfigured() {
        return !buyerInternalUrl.isEmpty() && !renderKey.isEmpty();
    }

    private static String stripSlash(String s) {
        if (s == null) {
            return "";
        }
        String t = s.strip();
        while (t.endsWith("/")) {
            t = t.substring(0, t.length() - 1);
        }
        return t;
    }
}
