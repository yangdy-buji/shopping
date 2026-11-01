package com.yuanyuan.trade.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.TaxResult;
import java.time.Instant;
import java.util.Map;

/**
 * 计价快照（Redis，键 submitToken，10 分钟）：只用于提交时比对与排查（交易“结算会话与试算”第 2 步）。
 *
 * @param lineAmounts lineKey → 行实付（比对变化原因）
 * @param groupFreights groupKey → 基础运费
 * @param challengeRequired 试算阶段风控要求人机验证，提交须带 captchaToken
 * @param riskBlocked 试算阶段风控拒绝
 */
public record PriceSnapshot(
        String sid,
        long userId,
        long version,
        Money payAmount,
        Money taxAmount,
        Map<String, Money> lineAmounts,
        Map<String, Money> groupFreights,
        String quoteId,
        String promotionVersionDigest,
        String taxInputDigest,
        TaxResult taxResult,
        boolean challengeRequired,
        boolean riskBlocked,
        String riskDecisionId,
        Instant createdAt) {}
