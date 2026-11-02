package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.trade.api.PriceCalcApi;
import com.yuanyuan.trade.domain.TradePricingInput;

/** 测试访问计价包内的静态映射（选券模式 → Selection、详情页券提示）。 */
public final class PricingTestAccess {

    private PricingTestAccess() {}

    public static PromotionCalcApi.Selection selection(TradePricingInput in) {
        return OrderPromotionStep.selection(in);
    }

    public static PriceCalcApi.CouponHint hint(PromotionCalcApi.QuoteResult q) {
        return PriceCalcService.hint(q);
    }
}
