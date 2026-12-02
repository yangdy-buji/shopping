package com.yuanyuan.common.site;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * 启动时把站点参数写入进程级的 {@link SiteIdentity}（{@code shop.biz.site-identity}，中国站设计 §5.3，变更 cn-#3）与
 * {@link SiteContext}（{@code shop.site.currency}，§5.1，cn-#1）。排在最后，读到的是合并了 profile（如 {@code cn}）之后的值；
 * 没配时不写（只出现在不带 app 配置的模块测试里，取美国站的值）。
 */
public class SiteEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    public static final String SITE_IDENTITY = "shop.biz.site-identity";
    public static final String CURRENCY = "shop.site.currency";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String identity = environment.getProperty(SITE_IDENTITY);
        if (identity != null && !identity.isBlank()) {
            SiteIdentity.initialize(identity);
        }
        String currency = environment.getProperty(CURRENCY);
        if (currency != null && !currency.isBlank()) {
            SiteContext.initialize(currency);
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
