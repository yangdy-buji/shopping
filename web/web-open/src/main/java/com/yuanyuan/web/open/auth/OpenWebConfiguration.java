package com.yuanyuan.web.open.auth;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.BodyLimitFilter;
import com.yuanyuan.common.web.FilterErrors;
import com.yuanyuan.user.api.OpenApiKeyApi;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.json.JsonMapper;

/**
 * 注册 /open/** 与 /mcp（发品 MCP，变更 iteration-5 #60）的 API Key 鉴权拦截器与请求体上限过滤器
 * （技能包 /skills、/.well-known、/llms.txt 为静态公开内容，不经过它们）。
 */
@Configuration(proxyBeanMethods = false)
class OpenWebConfiguration implements WebMvcConfigurer {

    /**
     * 传输层请求体上限缺省 1 MiB（sys_config open.max-body-bytes）：只挡多 MB 的请求体进内存；发品文档 256 KB 的业务上限仍由发品协议判定
     * （LISTING_DOCUMENT_TOO_LARGE），JSON 包装（转义、非 ASCII 字符写成转义序列）会让同一文档变大，所以这里留 4 倍余量（变更 iteration-5 #855）。
     */
    static final int DEFAULT_MAX_BODY_BYTES = 1024 * 1024;

    private final OpenApiKeyApi keys;
    private final OpenRateLimiter limiter;

    OpenWebConfiguration(OpenApiKeyApi keys, OpenRateLimiter limiter) {
        this.keys = keys;
        this.limiter = limiter;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new ApiKeyInterceptor(keys, limiter)).addPathPatterns("/open/**", "/mcp");
    }

    @Bean
    FilterRegistrationBean<BodyLimitFilter> openBodyLimitFilter(
            SysConfig config,
            JsonMapper json,
            ObjectProvider<ShopMessages> messages,
            ObjectProvider<LocaleResolver> localeResolver) {
        FilterRegistrationBean<BodyLimitFilter> bean = new FilterRegistrationBean<>(new BodyLimitFilter(
                List.of("/open/", "/mcp"),
                Set.of(),
                () -> config.getInt("open.max-body-bytes", DEFAULT_MAX_BODY_BYTES),
                new FilterErrors(json, messages.getIfAvailable(), localeResolver.getIfAvailable())));
        bean.addUrlPatterns("/*");
        // TrustedProxyFilter（最先）、SecurityHeadersFilter（+10）之后，会话（+50）之前；与 B2B 的上限过滤器同一档位，路径不重叠
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE + 40);
        return bean;
    }
}
