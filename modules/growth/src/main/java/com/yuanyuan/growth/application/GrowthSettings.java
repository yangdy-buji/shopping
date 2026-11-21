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
 * G3 发布：feature_flag {@code growth.publish} 与 {@code growth.publish.<平台>}（默认关）；sys_config {@code growth.publish.max-attempts}（6）、
 * {@code growth.publish.prewarm-minutes}（15）。
 * 出图：{@code shop.buyer-web.internal-url}（买家站内网地址，与内容发布失效共用）与 {@code shop.growth.render-key}（环境变量 GROWTH_RENDER_KEY，
 * 部署脚本生成，与买家站共享），任一为空则出图不可用。
 */
@Component
public class GrowthSettings {

    private static final Logger log = LoggerFactory.getLogger(GrowthSettings.class);

    public static final String FLAG = "growth.enabled";
    public static final String AI_FLAG = "growth.ai-creative";
    /** 社媒自动发布总开关（G3）；按平台另有 {@code growth.publish.<平台小写>}。 */
    public static final String PUBLISH_FLAG = "growth.publish";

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

    /** 自动发布：总开关 growth.enabled 与 growth.publish 都打开。 */
    public boolean publishEnabled() {
        return enabled() && flags.isOn(PUBLISH_FLAG);
    }

    /** 某平台的自动发布开关 {@code growth.publish.<平台小写>}（新账号逐个放开）。 */
    public boolean platformPublishEnabled(com.yuanyuan.growth.api.Platform p) {
        return flags.isOn(PUBLISH_FLAG + "." + p.utmSource());
    }

    /** 可重试错误的最多尝试次数（sys_config growth.publish.max-attempts，缺省 6）。 */
    public int publishMaxAttempts() {
        return Math.max(1, safeInt("growth.publish.max-attempts", 6));
    }

    /** 到期前预热商品页的分钟数（growth.publish.prewarm-minutes，缺省 15；0 = 不预热）。 */
    public int prewarmMinutes() {
        return Math.max(0, safeInt("growth.publish.prewarm-minutes", 15));
    }

    private int safeInt(String key, int def) {
        try {
            return config.getInt(key, def);
        } catch (NumberFormatException e) {
            log.warn("{} 不是整数，按 {}", key, def);
            return def;
        }
    }

    // ---------------------------------------------------------------- G4 联动与效果（默认关）

    public static final String BIO_FLAG = "growth.bio";
    public static final String OFFER_PAUSE_FLAG = "growth.offer-pause";
    public static final String COUPON_FLAG = "growth.channel-coupon";

    /** link-in-bio 页（G4）：关闭时公开接口没有条目，发布后也不自动置顶。 */
    public boolean bioEnabled() {
        return flags.isOn(BIO_FLAG);
    }

    /** 商品下架 / 无货时暂停引用它的排期帖（G4）。 */
    public boolean offerPauseEnabled() {
        return flags.isOn(OFFER_PAUSE_FLAG);
    }

    public boolean channelCouponEnabled() {
        return flags.isOn(COUPON_FLAG);
    }

    /** 发布后在 bio 页置顶的天数（growth.bio.pin-days，缺省 14；0 = 不过期）。 */
    public int bioPinDays() {
        return Math.max(0, safeInt("growth.bio.pin-days", 14));
    }

    public int bioMaxEntries() {
        return Math.max(1, Math.min(100, safeInt("growth.bio.max-entries", 20)));
    }

    /** 渠道券码总兑换次数上限（growth.coupon.max-redemptions，缺省 200）。 */
    public int couponMaxRedemptions() {
        return Math.max(1, safeInt("growth.coupon.max-redemptions", 200));
    }

    /** 渠道券码前缀（只留大写字母与数字，最长 10 位，缺省 VS）。 */
    public String couponPrefix() {
        String raw = config.getString("growth.coupon.prefix", "VS");
        String p = raw == null
                ? ""
                : raw.strip().toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (p.length() > 10) {
            p = p.substring(0, 10);
        }
        return p.isEmpty() ? "VS" : p;
    }

    /** 平台承担的券模板、活动未设预算时每个码的预算（growth.coupon.budget，美元，缺省 200.00）。 */
    public java.math.BigDecimal couponBudget() {
        String raw = config.getString("growth.coupon.budget", "200.00");
        try {
            java.math.BigDecimal v = new java.math.BigDecimal(raw.strip());
            return v.signum() > 0 ? v : new java.math.BigDecimal("200.00");
        } catch (NumberFormatException e) {
            log.warn("growth.coupon.budget 不是金额，按 200.00");
            return new java.math.BigDecimal("200.00");
        }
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
