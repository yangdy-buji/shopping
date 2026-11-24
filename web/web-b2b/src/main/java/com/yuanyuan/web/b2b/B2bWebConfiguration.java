package com.yuanyuan.web.b2b;

import com.yuanyuan.common.i18n.ShopMessages;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.LocaleResolver;
import tools.jackson.databind.json.JsonMapper;

/** 注册 /api/b2b/** 的边缘密钥过滤器。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class B2bWebConfiguration {

    @Bean
    FilterRegistrationBean<EdgeKeyFilter> edgeKeyFilter(
            @Value("${shop.b2b.edge-keys:}") List<String> keys,
            JsonMapper json,
            ObjectProvider<ShopMessages> messages,
            ObjectProvider<LocaleResolver> localeResolver) {
        FilterRegistrationBean<EdgeKeyFilter> bean = new FilterRegistrationBean<>(
                new EdgeKeyFilter(keys, json, messages.getIfAvailable(), localeResolver.getIfAvailable()));
        // 区域在过滤器里按规范化路径判断，不靠 servlet 映射
        bean.addUrlPatterns("/*");
        // TrustedProxyFilter（最先）、SecurityHeadersFilter（+10）之后，Spring Session（+50）与 CsrfFilter（+100）之前
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return bean;
    }
}
