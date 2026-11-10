package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.promotion.api.PromotionCalcApi.Nudge;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult;
import com.yuanyuan.trade.api.CartApi.PromoHint;
import com.yuanyuan.trade.api.PriceCalcApi.SellerPromoHint;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 营销凑单提示（Nudge）→ 交易视图（iteration-4 #331）。购物车店铺分组（CartViews）与 {@code PriceCalcApi.cart} 共用同一来源：
 * CART 模式计价时营销 quote 给出的 nudges（只有满减差额；运费优惠只在 CONFIRM / SUBMIT 计算）。没有卖家的旧式 Nudge 丢弃。
 */
public final class PromoNudges {

    private PromoNudges() {}

    /** 按卖家分组（保持营销给出的顺序）。 */
    public static Map<Long, List<PromoHint>> bySeller(PricingService.Priced priced) {
        return bySeller(quote(priced));
    }

    public static Map<Long, List<PromoHint>> bySeller(QuoteResult q) {
        Map<Long, List<PromoHint>> out = new LinkedHashMap<>();
        for (Nudge n : nudges(q)) {
            out.computeIfAbsent(n.sellerId(), k -> new ArrayList<>()).add(hint(n));
        }
        return out;
    }

    /** PriceCalcApi.cart 的 hints。 */
    public static List<SellerPromoHint> sellerHints(PricingService.Priced priced) {
        return sellerHints(quote(priced));
    }

    static List<SellerPromoHint> sellerHints(QuoteResult q) {
        List<SellerPromoHint> out = new ArrayList<>();
        for (Nudge n : nudges(q)) {
            out.add(new SellerPromoHint(n.sellerId(), n.text(), n.shortfall(), n.messageKey(), n.args()));
        }
        return out;
    }

    static PromoHint hint(Nudge n) {
        return new PromoHint(
                n.kind() == null ? null : n.kind().name(),
                n.promotionId(),
                n.shortfall(),
                n.reward(),
                n.text(),
                n.messageKey(),
                n.args());
    }

    private static QuoteResult quote(PricingService.Priced priced) {
        return priced == null || priced.context() == null
                ? null
                : priced.context().facts().quoteResult;
    }

    private static List<Nudge> nudges(QuoteResult q) {
        if (q == null || q.nudges() == null) {
            return List.of();
        }
        return q.nudges().stream().filter(n -> n.sellerId() != null).toList();
    }
}
