package com.yuanyuan.web.b2b;

import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.BodyLimitFilter;
import com.yuanyuan.common.web.FilterErrors;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.LocaleResolver;
import tools.jackson.databind.json.JsonMapper;

/** 注册 /api/b2b/** 的边缘密钥与请求体上限过滤器。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class B2bWebConfiguration {

    /** /api/b2b/** 的请求体上限。 */
    static final int MAX_BODY_BYTES = 256 * 1024;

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

    @Bean
    FilterRegistrationBean<BodyLimitFilter> b2bBodyLimitFilter(
            JsonMapper json, ObjectProvider<ShopMessages> messages, ObjectProvider<LocaleResolver> localeResolver) {
        // /api/b2b/** 请求体上限 256KB（附件上传走 multipart 的上限，不经过）
        FilterRegistrationBean<BodyLimitFilter> bean = new FilterRegistrationBean<>(new BodyLimitFilter(
                List.of(EdgeKeyFilter.PREFIX),
                Set.of(EdgeKeyFilter.PREFIX + "v1/uploads"),
                () -> MAX_BODY_BYTES,
                new FilterErrors(json, messages.getIfAvailable(), localeResolver.getIfAvailable())));
        bean.addUrlPatterns("/*");
        // 边缘密钥（+20）、MultipartScopeFilter（+30）之后，会话（+50）之前
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 40);
        return bean;
    }
}
