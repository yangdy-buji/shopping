package com.yuanyuan.app.site;

import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.merchant.api.MerchantApi;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.stereotype.Component;

/**
 * 站点时区以外的美西时区残留（中国站设计 §5.2，变更 cn-#2、cn-#23、cn-#25）。站点业务日时区不是 America/Los_Angeles 时：
 *
 * <ul>
 *   <li>配置：任何生效的配置项取值仍是 America/Los_Angeles —— 拒绝启动（部署配置能改，改完重启）
 *   <li>数据：启用中的仓库与门店时区仍是 America/Los_Angeles（共享迁移种下的美国站样例）—— 只记 ERROR，不拦启动，否则只能在后台改的数据会让首次启动卡死
 * </ul>
 *
 * 一次性命令角色不执行；美国站（时区即洛杉矶）直接跳过。
 */
@Component
@Profile("!migrate & !staff-import & !site-init")
class SiteZoneResidueCheck implements SmartInitializingSingleton {

    /** 美国站业务日时区（站点时区的缺省值）。 */
    static final String US_ZONE = SiteContext.DEFAULT_BUSINESS_ZONE.getId();

    private static final Logger log = LoggerFactory.getLogger(SiteZoneResidueCheck.class);

    private final ConfigurableEnvironment environment;
    private final WarehouseAdminApi warehouses;
    private final MerchantApi merchants;

    SiteZoneResidueCheck(ConfigurableEnvironment environment, WarehouseAdminApi warehouses, MerchantApi merchants) {
        this.environment = environment;
        this.warehouses = warehouses;
        this.merchants = merchants;
    }

    @Override
    public void afterSingletonsInstantiated() {
        ZoneId site = SiteContext.businessZone();
        if (site.getId().equals(US_ZONE)) {
            return;
        }
        List<String> keys = configResidue(environment);
        if (!keys.isEmpty()) {
            throw new IllegalStateException("site business zone is " + site + " but these settings are still " + US_ZONE
                    + " (design 23 §5.2, cn-#2): " + keys);
        }
        List<String> rows = dataResidue();
        if (!rows.isEmpty()) {
            log.error(
                    "site business zone is {} but these active rows are still {} (fix in admin): {}",
                    site,
                    US_ZONE,
                    rows);
        }
    }

    /** 生效值为美西时区的配置项（同名键只看生效值，被 profile 覆盖掉的不算）。 */
    static List<String> configResidue(ConfigurableEnvironment environment) {
        TreeSet<String> names = new TreeSet<>();
        for (var source : environment.getPropertySources()) {
            if (source instanceof EnumerablePropertySource<?> e) {
                for (String name : e.getPropertyNames()) {
                    names.add(name);
                }
            }
        }
        List<String> hits = new ArrayList<>();
        for (String name : names) {
            String value;
            try {
                value = environment.getProperty(name);
            } catch (RuntimeException unresolvable) {
                continue;
            }
            if (value != null && value.strip().equals(US_ZONE)) {
                hits.add(name);
            }
        }
        return hits;
    }

    List<String> dataResidue() {
        List<String> rows = new ArrayList<>();
        warehouses.listWarehouses(MerchantApi.SELF_SELLER_ID).stream()
                .filter(w -> "ACTIVE".equals(w.status()) && US_ZONE.equals(w.timezone()))
                .forEach(w -> rows.add("warehouse " + w.code()));
        merchants.listStores(MerchantApi.SELF_SELLER_ID, true).stream()
                .filter(s -> US_ZONE.equals(s.timezone()))
                .forEach(s -> rows.add("store " + s.id()));
        return rows;
    }
}
