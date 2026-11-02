package com.yuanyuan.promotion.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.FreeShippingRule;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.ThresholdRules;

/**
 * 计算用的生效活动（ACTIVE 且在起止时间内，读时判定）。
 *
 * @param budgetRemaining 剩余预算，null 表示不限
 */
public record PromotionRule(
        long id,
        long sellerId,
        PromotionType type,
        String name,
        ScopeRule scope,
        ThresholdRules thresholdRules,
        FreeShippingRule freeShippingRule,
        boolean includeSalePrice,
        Bearer bearer,
        int priority,
        int version,
        Money budgetRemaining) {}
