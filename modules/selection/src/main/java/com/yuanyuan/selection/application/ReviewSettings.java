package com.yuanyuan.selection.application;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.selection.domain.ReviewRules;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 上架后复盘的开关与参数（平台 SPI 计划 X4；V202612229376）。读不到或不合法用缺省。 */
@Component
public class ReviewSettings {

    public static final String FLAG = "selection.review";

    private static final Logger log = LoggerFactory.getLogger(ReviewSettings.class);

    /** 复盘后改标题 / 主图的动作编码（策略 limits 的 perProductPerWeek 是每周上限）。 */
    public static final String RETITLE = "listing.retitle";

    private final FeatureFlags flags;
    private final SysConfig config;
    private final GatewayLink gateway;

    ReviewSettings(FeatureFlags flags, SysConfig config, GatewayLink gateway) {
        this.flags = flags;
        this.config = config;
        this.gateway = gateway;
    }

    public boolean enabled() {
        return flags.isOn(SelectionSettings.FLAG) && flags.isOn(FLAG);
    }

    public ReviewRules.Limits limits() {
        return new ReviewRules.Limits(
                decimal("selection.review.return-rate-max", "0.15"),
                decimal("selection.review.dispute-rate-max", "0.05"),
                Math.max(1, intValue("selection.review.rate-min-orders", 5)),
                Math.max(1, intValue("selection.review.oos-days-max", 14)));
    }

    /** 加推草稿的目标平台（growth 的 Platform 名）。 */
    public List<String> boostPlatforms() {
        List<String> out = Arrays.stream(config.getString("selection.review.boost-platforms", "PINTEREST")
                        .split(","))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .map(String::toUpperCase)
                .distinct()
                .toList();
        return out.isEmpty() ? List.of("PINTEREST") : out;
    }

    /**
     * 改标题 / 主图：每个商品每 7 天最多几次（AGW：动作 listing.retitle 策略 limits 的 perProductPerWeek，原 sys_config
     * selection.review.retitle-per-week 已迁过去；缺省 1）。
     */
    public int adjustPerWeek() {
        return gateway.limit(RETITLE, "perProductPerWeek", 1);
    }

    private int intValue(String key, int def) {
        try {
            return config.getInt(key, def);
        } catch (RuntimeException e) {
            log.warn("sys_config {} is not an integer; using {}", key, def);
            return def;
        }
    }

    private BigDecimal decimal(String key, String def) {
        try {
            BigDecimal v = new BigDecimal(config.getString(key, def).strip());
            return v.signum() < 0 ? new BigDecimal(def) : v;
        } catch (RuntimeException e) {
            log.warn("sys_config {} is not a decimal; using {}", key, def);
            return new BigDecimal(def);
        }
    }
}
