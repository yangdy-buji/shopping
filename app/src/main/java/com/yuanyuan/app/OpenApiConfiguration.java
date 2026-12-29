package com.yuanyuan.app;

import com.yuanyuan.common.PageQuery;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 文档按接口模块分组（API 与鉴权规范 §2）：/v3/api-docs/{buyer|admin|open|b2b}。
 * 前端由 buyer、admin 两组生成 TypeScript 客户端（frontend/api-client），CI 与上一版比对破坏性变更。
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfiguration {

    @Bean
    GroupedOpenApi buyerApi() {
        return GroupedOpenApi.builder()
                .group("buyer")
                .pathsToMatch("/api/buyer/v1/**")
                .addOpenApiCustomizer(pageSizeDescription(BUYER_LIST_MAX_SIZE))
                .build();
    }

    @Bean
    GroupedOpenApi adminApi() {
        return GroupedOpenApi.builder()
                .group("admin")
                .pathsToMatch("/api/admin/v1/**")
                .addOpenApiCustomizer(pageSizeDescription(PageQuery.MAX_SIZE))
                .build();
    }

    /** 商家后台接口（变更 iteration-5 #1065）。 */
    @Bean
    GroupedOpenApi sellerApi() {
        return GroupedOpenApi.builder()
                .group("seller")
                .pathsToMatch("/api/seller/v1/**")
                .addOpenApiCustomizer(pageSizeDescription(PageQuery.MAX_SIZE))
                .build();
    }

    @Bean
    GroupedOpenApi openApi() {
        return GroupedOpenApi.builder()
                .group("open")
                .pathsToMatch("/open/**")
                .addOpenApiCustomizer(pageSizeDescription(PageQuery.MAX_SIZE))
                .build();
    }

    /** B2B 贸易站买家接口（设计 22-B2B 贸易站 §8）；站点仓库按这份契约手写类型。 */
    @Bean
    GroupedOpenApi b2bApi() {
        return GroupedOpenApi.builder()
                .group("b2b")
                .pathsToMatch("/api/b2b/v1/**")
                .addOpenApiCustomizer(pageSizeDescription(BUYER_LIST_MAX_SIZE))
                .build();
    }

    /** 买家端订单 / 售后 / 券 / 工单列表在接口层另限 50（搜索 size ≤ 48 见其接口说明，不在此覆盖）。 */
    static final int BUYER_LIST_MAX_SIZE = 50;

    /**
     * 统一给页码分页的 size 查询参数补说明（review 跟进 D）：超过上限按上限截断，不返回 400。只补没有说明的参数，
     * 不加 schema.maximum（加了会让生成的客户端或网关校验直接拒绝超限值，与“截断”语义不符）。
     */
    static OpenApiCustomizer pageSizeDescription(int max) {
        String text = "Page size, at most %d; larger values are truncated to %d.".formatted(max, max);
        return api -> {
            if (api.getPaths() == null) {
                return;
            }
            api.getPaths().forEach((path, item) -> {
                if (path.endsWith("/search")) {
                    return;
                }
                item.readOperations().forEach(op -> {
                    if (op.getParameters() == null) {
                        return;
                    }
                    for (Parameter p : op.getParameters()) {
                        if ("size".equals(p.getName()) && "query".equals(p.getIn()) && p.getDescription() == null) {
                            p.setDescription(text);
                        }
                    }
                });
            });
        };
    }
}
