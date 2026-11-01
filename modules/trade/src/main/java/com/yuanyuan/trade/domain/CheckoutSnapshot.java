package com.yuanyuan.trade.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.PriceSnapshot;
import com.yuanyuan.pricing.core.TaxResult;
import java.time.Instant;

/**
 * 结算计价快照（Redis，键 submitToken，10 分钟；交易“结算会话与试算”第 2 步）：金额部分用 shop-pricing-core 的 {@link PriceSnapshot}
 * （价格版本、营销试算、运费、税务计算 ID 与计税输入摘要、合计；SUBMIT 时 changesTo 给出变化原因），另存会话版本、税务结果（摘要一致时复用）
 * 与试算阶段的风控结论。只用于提交时比对与排查。
 *
 * @param riskVerdict 试算阶段 RiskApi.assess 的结论（ALLOW / CHALLENGE / BLOCK；降级为 ALLOW）
 */
public record CheckoutSnapshot(
        String sid,
        long userId,
        long version,
        PriceSnapshot amounts,
        TaxResult taxResult,
        String riskVerdict,
        Instant createdAt) {

    public Money payAmount() {
        return amounts.totals().pay();
    }

    public CheckoutSnapshot withVersion(long next) {
        return new CheckoutSnapshot(sid, userId, next, amounts, taxResult, riskVerdict, createdAt);
    }
}
