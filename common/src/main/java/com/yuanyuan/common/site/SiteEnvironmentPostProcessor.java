package com.yuanyuan.common.site;

import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * 启动时把站点参数写入进程级的 {@link SiteIdentity}（{@code shop.biz.site-identity}，中国站设计 §5.3，变更 cn-#3）与
 * {@link SiteContext}（{@code shop.site.currency}，§5.1，cn-#1；{@code shop.site.business-zone}，§5.2，cn-#2；{@code shop.site.country}，§5.5，cn-#24）。排在最后，读到的是
 * 合并了 profile（如 {@code cn}）之后的值；没配时不写（只出现在不带 app 配置的模块测试里，取美国站的值）。业务日时区没配时另补一个
 * 最低优先级的缺省值，让定时任务的 {@code zone = "${shop.site.business-zone}"} 在任何上下文里都能解析。站点品牌按站点身份的
 * {@code settings.brand} 写入 {@link SiteBrand}（用户 2026-12-17：品牌按业务身份配置）。
 */
public class SiteEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    public static final String SITE_IDENTITY = "shop.biz.site-identity";
    public static final String CURRENCY = "shop.site.currency";
    public static final String BUSINESS_ZONE = "shop.site.business-zone";
    public static final String COUNTRY = "shop.site.country";

    private static final String BRAND_PREFIX = "shop.biz.identities";
    private static final String BRAND_SUFFIX = ".settings.brand.";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String identity = environment.getProperty(SITE_IDENTITY);
        if (identity != null && !identity.isBlank()) {
            SiteIdentity.initialize(identity);
            String brand = brandSetting(environment, identity.strip(), "name");
            if (brand != null) {
                SiteBrand.initialize(brand, brandSetting(environment, identity.strip(), "wordmark"));
            }
        }
        String currency = environment.getProperty(CURRENCY);
        if (currency != null && !currency.isBlank()) {
            SiteContext.initialize(currency);
        }
        String country = environment.getProperty(COUNTRY);
        if (country != null && !country.isBlank()) {
            SiteContext.initializeCountry(country);
        }
        String zone = environment.getProperty(BUSINESS_ZONE);
        if (zone != null && !zone.isBlank()) {
            SiteContext.initializeBusinessZone(zone);
        } else {
            environment
                    .getPropertySources()
                    .addLast(new MapPropertySource(
                            "shop-site-defaults",
                            Map.of(BUSINESS_ZONE, SiteContext.businessZone().getId())));
        }
    }

    /**
     * 站点品牌（用户 2026-12-17：品牌按业务身份配置）：{@code shop.biz.identities."[<身份>]".settings.brand.<key>}，
     * 沿身份链往上取（{@code vsmall.2c} → {@code 2c}，去掉最左一段）；都没配为 {@code null}。身份写不写方括号都认。
     */
    static String brandSetting(ConfigurableEnvironment environment, String identity, String key) {
        for (String id = identity; !id.isEmpty(); ) {
            for (String prop : new String[] {
                BRAND_PREFIX + "[" + id + "]" + BRAND_SUFFIX + key, BRAND_PREFIX + "." + id + BRAND_SUFFIX + key
            }) {
                String v = environment.getProperty(prop);
                if (v != null && !v.isBlank()) {
                    return v.strip();
                }
            }
            int dot = id.indexOf('.');
            id = dot < 0 ? "" : id.substring(dot + 1);
        }
        return null;
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
