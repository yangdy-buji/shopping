package com.yuanyuan.common.site;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * 启动时把 {@code shop.biz.site-identity} 写入 {@link SiteIdentity}（中国站设计 §5.3 第 1 条，变更 cn-#3）。排在最后，读到的是
 * 合并了 profile（如 {@code cn}）之后的值；没配时不写（只出现在不带 app 配置的模块测试里，取 {@link SiteIdentity#DEFAULT}）。
 */
public class SiteIdentityEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    public static final String PROPERTY = "shop.biz.site-identity";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String value = environment.getProperty(PROPERTY);
        if (value != null && !value.isBlank()) {
            SiteIdentity.initialize(value);
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
