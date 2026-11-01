package com.yuanyuan.promotion.api;

import java.util.Set;

/**
 * 适用范围（设计在 promotion.domain，运营接口引用故放 api）；各集合为空表示不限，排除优先于包含。
 *
 * @param includeServices 默认 false：安装等服务子行不参与、不计门槛
 * @param subscriptionFirstPeriodOnly 默认 true：续费不享受
 */
public record ScopeRule(
        Set<String> fulfillmentTypes,
        Set<Long> categoryIds,
        Set<Long> brandIds,
        Set<Long> productIds,
        Set<Long> offerIds,
        Set<Long> excludeProductIds,
        Set<Long> excludeOfferIds,
        Set<String> tagCodes,
        Set<String> excludeTagCodes,
        boolean includeServices,
        boolean subscriptionFirstPeriodOnly) {}
