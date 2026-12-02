package com.yuanyuan.supply.application;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.site.SiteIdentity;
import java.math.BigDecimal;
import java.time.Duration;
import org.springframework.stereotype.Component;

/** 供应链的开关与可热调参数（V202612229313）。开关不存在视为关闭。 */
@Component
public class SupplySettings {

    public static final String FLAG_ENABLED = "supply.enabled";
    public static final String FLAG_SUBMIT = "supply.po.submit";
    public static final String FLAG_SYNC = "supply.sync";
    /** 索赔提交、跟踪与截止提醒（S9，V202612229417）。 */
    public static final String FLAG_CLAIMS = "supply.claims";
    /** 余额流水同步、对账与水位告警（S9）。 */
    public static final String FLAG_WALLET_RECON = "supply.wallet-recon";

    /** 供应商下架 / 成本暂停联动 offer（平台 SPI S10，V202612229392）；商品模块的监听器读同一个开关。 */
    public static final String FLAG_OFFER_SYNC = "supply.offer-sync";

    /** 供应链自身（与订单无关的事件、调用）使用的业务身份。 */
    /** 本站点的自营直发身份（变更 cn-#3）。 */
    public static String dropshipIdentity() {
        return SiteIdentity.dropshipSelf();
    }

    /** 一期自营：虚拟仓与绑定都属于平台卖家。 */
    public static final long SELF_SELLER_ID = 1L;

    private final FeatureFlags flags;
    private final SysConfig config;

    public SupplySettings(FeatureFlags flags, SysConfig config) {
        this.flags = flags;
        this.config = config;
    }

    public boolean enabled() {
        return flags.isOn(FLAG_ENABLED);
    }

    public boolean submitEnabled() {
        return enabled() && flags.isOn(FLAG_SUBMIT);
    }

    public boolean syncEnabled() {
        return enabled() && flags.isOn(FLAG_SYNC);
    }

    /** 停掉下架或成本暂停的货源（虚拟仓清零、库存同步跳过）：与 {@link #syncEnabled()} 同时打开才生效。 */
    public boolean offerSyncEnabled() {
        return syncEnabled() && flags.isOn(FLAG_OFFER_SYNC);
    }

    public BigDecimal maxOverrun() {
        return config.get("supply.po.max-overrun")
                .map(String::trim)
                .map(BigDecimal::new)
                .orElse(new BigDecimal("0.05"));
    }

    /** 运费容差比例（S3c，platform-spi #348，V202612229369）。 */
    public BigDecimal freightOverrun() {
        return config.get("supply.po.freight-overrun")
                .map(String::trim)
                .map(BigDecimal::new)
                .orElse(new BigDecimal("0.10"));
    }

    /** 运费容差绝对下限（美元）。 */
    public BigDecimal freightOverrunMin() {
        return config.get("supply.po.freight-overrun-min")
                .map(String::trim)
                .map(BigDecimal::new)
                .orElse(new BigDecimal("1.00"));
    }

    /** 预询价选物流方式的最慢天数上限。 */
    public int freightMaxDays() {
        return config.get("supply.po.freight-max-days")
                .map(String::trim)
                .map(Integer::parseInt)
                .orElse(10);
    }

    public BigDecimal costPauseThreshold() {
        return config.get("supply.cost.pause-threshold")
                .map(String::trim)
                .map(BigDecimal::new)
                .orElse(new BigDecimal("0.05"));
    }

    public Duration webhookStaleAfter() {
        return config.getDuration("supply.webhook.stale-after", Duration.ofHours(6));
    }

    /** 选品校验：每个变体的最低库存（S8，platform-spi #393）。 */
    public long curationMinStock() {
        return config.get("supply.curation.min-stock")
                .map(String::trim)
                .map(Long::parseLong)
                .orElse(10L);
    }

    /** 选品校验：供应商承诺发货天数上限（S8，platform-spi #393）。 */
    public int curationMaxSlaDays() {
        return config.get("supply.curation.max-sla-days")
                .map(String::trim)
                .map(Integer::parseInt)
                .orElse(5);
    }

    public Duration retryMaxBackoff() {
        return config.getDuration("supply.po.retry-max-backoff", Duration.ofHours(1));
    }

    public boolean claimsEnabled() {
        return enabled() && flags.isOn(FLAG_CLAIMS);
    }

    public boolean walletReconEnabled() {
        return enabled() && flags.isOn(FLAG_WALLET_RECON);
    }

    /** 索赔提交时限（S9）：缺省 30 天，CJ 实际时限待登录政策页确认（wave4 S9-3）。 */
    public Duration claimSubmitWithin() {
        return config.getDuration("supply.claim.submit-within", Duration.ofDays(30));
    }

    /** 余额水位天数（S9）：水位 = 近 7 天日均采购扣款 × 本值。 */
    public int walletLowDays() {
        return config.get("supply.wallet.low-days")
                .map(String::trim)
                .map(Integer::parseInt)
                .orElse(3);
    }

    /** 连续多少天没有采购扣款时告警（S9）。 */
    public int walletIdleAlertDays() {
        return config.get("supply.wallet.idle-alert-days")
                .map(String::trim)
                .map(Integer::parseInt)
                .orElse(7);
    }
}
