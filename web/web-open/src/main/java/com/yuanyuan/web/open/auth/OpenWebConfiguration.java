package com.yuanyuan.web.open.auth;

import com.yuanyuan.user.api.OpenApiKeyApi;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 注册 /open/** 与 /mcp（发品 MCP，变更 iteration-5 #60）的 API Key 鉴权拦截器（技能包 /skills、/.well-known、/llms.txt 为静态公开内容，不经过它）。 */
@Configuration(proxyBeanMethods = false)
class OpenWebConfiguration implements WebMvcConfigurer {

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
}
