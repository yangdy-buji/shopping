package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.LicenseScope;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 素材库与内容红线的开关与参数（平台 SPI 计划 G1，迁移 V202612229345；每次现读）：
 *
 * <ul>
 *   <li>开关 {@code agent.assets}（默认关）：关闭时登记照收，引用校验一律「素材库未启用」不可用；
 *   <li>开关 {@code agent.content-guard}（默认关）：关闭时内容检查只跑违禁词与功效宣称，不跑内容红线；
 *   <li>{@code agent.asset.supplier-default-license}：供应商图片缺省授权（JSON 数组，缺省 {@code ["SITE"]} 只许站内，待定 G1-2）；
 *       {@code agent.asset.supplier-license.<供应商 id>}：逐家覆盖（运营确认供应商协议允许社媒后配置）。
 * </ul>
 */
@Component
class AssetSettings {

    private static final Logger log = LoggerFactory.getLogger(AssetSettings.class);

    static final String ASSETS_FLAG = "agent.assets";
    static final String GUARD_FLAG = "agent.content-guard";
    static final String SUPPLIER_DEFAULT = "agent.asset.supplier-default-license";
    static final String SUPPLIER_PREFIX = "agent.asset.supplier-license.";

    private final FeatureFlags flags;
    private final SysConfig config;

    AssetSettings(FeatureFlags flags, SysConfig config) {
        this.flags = flags;
        this.config = config;
    }

    boolean assetsEnabled() {
        return flags.isOn(ASSETS_FLAG);
    }

    boolean contentGuardEnabled() {
        return flags.isOn(GUARD_FLAG);
    }

    /** 供应商图片的缺省授权：逐家配置优先，其次全局缺省；读不懂时只许站内并 WARN（宁严勿松）。 */
    Set<LicenseScope> supplierLicense(long supplierId) {
        String own = config.getString(SUPPLIER_PREFIX + supplierId, null);
        String raw = own != null ? own : config.getString(SUPPLIER_DEFAULT, null);
        if (raw == null || raw.isBlank()) {
            return EnumSet.of(LicenseScope.SITE);
        }
        try {
            return parseScopes(raw);
        } catch (IllegalArgumentException e) {
            log.warn("invalid supplier license config for supplier {}, fall back to SITE only", supplierId);
            return EnumSet.of(LicenseScope.SITE);
        }
    }

    /** 解析 {@code ["SITE","SOCIAL_ORGANIC"]} 或 {@code SITE,SOCIAL_ORGANIC}；空数组为空集合。 */
    static Set<LicenseScope> parseScopes(String raw) {
        String body = raw.strip();
        if (body.startsWith("[") && body.endsWith("]")) {
            body = body.substring(1, body.length() - 1);
        }
        Set<LicenseScope> out = EnumSet.noneOf(LicenseScope.class);
        for (String part : body.split(",")) {
            String name = part.strip().replace("\"", "").toUpperCase(Locale.ROOT);
            if (!name.isEmpty()) {
                out.add(LicenseScope.valueOf(name));
            }
        }
        return out;
    }
}
