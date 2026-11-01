package com.yuanyuan.app;

import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 文档按接口模块分组（API 与鉴权规范 §2）：/v3/api-docs/{buyer|admin|open}。
 * 前端由 buyer、admin 两组生成 TypeScript 客户端（frontend/api-client），CI 与上一版比对破坏性变更。
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfiguration {

    @Bean
    GroupedOpenApi buyerApi() {
        return GroupedOpenApi.builder()
                .group("buyer")
                .pathsToMatch("/api/buyer/v1/**")
                .build();
    }

    @Bean
    GroupedOpenApi adminApi() {
        return GroupedOpenApi.builder()
                .group("admin")
                .pathsToMatch("/api/admin/v1/**")
                .build();
    }

    @Bean
    GroupedOpenApi openApi() {
        return GroupedOpenApi.builder().group("open").pathsToMatch("/open/**").build();
    }
}
