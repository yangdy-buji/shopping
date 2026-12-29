package com.yuanyuan.web.seller;

import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.BodyLimitFilter;
import com.yuanyuan.common.web.FilterErrors;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.LocaleResolver;
import tools.jackson.databind.json.JsonMapper;

/** /api/seller/** 的请求体上限（文件走直传，不经后端）。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class SellerWebConfiguration {

    static final int MAX_BODY_BYTES = 256 * 1024;

    @Bean
    FilterRegistrationBean<BodyLimitFilter> sellerBodyLimitFilter(
            JsonMapper json, ObjectProvider<ShopMessages> messages, ObjectProvider<LocaleResolver> localeResolver) {
        FilterRegistrationBean<BodyLimitFilter> bean = new FilterRegistrationBean<>(new BodyLimitFilter(
                List.of(SellerSessions.PREFIX),
                Set.of(),
                () -> MAX_BODY_BYTES,
                new FilterErrors(json, messages.getIfAvailable(), localeResolver.getIfAvailable())));
        bean.addUrlPatterns("/*");
        // 会话（+50）之前
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 40);
        return bean;
    }
}
