package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.AmountDetail;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.trade.api.PriceCalcApi;
import com.yuanyuan.trade.api.PriceCalcApi.CouponHint;
import com.yuanyuan.trade.domain.TradePricingInput;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * 计价子域对外接口（专题“价格与金额一致性”§6.2）：DISPLAY 详情页预估到手价、CART 购物车小计，与结算同一引擎（不算运费与税）。
 * 迭代 2 营销为空实现，estimatedFinalPrice = effectivePrice。匿名结果的 60 秒缓存未做：价格模块不做本地缓存、详情页每次取当前价（迭代 1 #34、#90），
 * 营销真实规则（迭代 3）上线时与 PromotionChanged 失效一起加入（变更 #83）。
 */
@Service
class PriceCalcService implements PriceCalcApi {

    private final PricingService pricing;

    PriceCalcService(PricingService pricing) {
        this.pricing = pricing;
    }

    /**
     * 详情页预估到手价：每个 offer 单独按单件计价（DISPLAY），满减门槛与券都按单件判断，不把多个商品合在一起凑单；
     * 用到的券映射为 CouponHint（已领券 claimed = true；可领未领的模板 claimed = false，前端展示“领券后约”与领取入口）。
     */
    @Override
    public List<DisplayPriceView> display(DisplayPriceQuery query) {
        List<DisplayPriceView> out = new ArrayList<>();
        for (Long offerId : query.offerIds()) {
            List<PriceLine> lines = List.of(PricingService.line("d-" + offerId, offerId, null, Quantity.ONE));
            PricingService.Priced priced =
                    pricing.price(PricingMode.DISPLAY, query.userId(), lines, TradePricingInput.empty());
            CouponHint hint = hint(priced.context().facts().quoteResult);
            List<String> tags = new ArrayList<>();
            var q = priced.context().facts().quoteResult;
            if (q != null && q.applied() != null) {
                for (var a : q.applied()) {
                    if (a.kind() == com.yuanyuan.promotion.api.PromoKind.ORDER_PROMO && a.name() != null) {
                        tags.add(a.name());
                    }
                }
            }
            for (PriceResult.LineResult lr : priced.result().lines()) {
                if (lr.priceVersion() == 0 && lr.unitPrice().isZero()) {
                    continue; // 无有效价格
                }
                Money finalPrice = lr.unitPrice().minus(lr.discountAmount());
                out.add(new DisplayPriceView(
                        lr.offerId(),
                        lr.regularPrice(),
                        lr.unitPrice(),
                        finalPrice,
                        tags,
                        hint,
                        lr.priceVersion(),
                        hint != null && !hint.claimed()));
            }
        }
        return out;
    }

    static CouponHint hint(com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult q) {
        if (q == null || q.applied() == null) {
            return null;
        }
        for (var a : q.applied()) {
            if (a.kind() != com.yuanyuan.promotion.api.PromoKind.COUPON) {
                continue;
            }
            if ("COUPON".equals(a.refType())) {
                Long templateId = q.couponOptions() == null
                        ? null
                        : q.couponOptions().stream()
                                .filter(o -> a.refId().equals(o.couponId()))
                                .map(com.yuanyuan.promotion.api.PromotionCalcApi.CouponOption::templateId)
                                .findFirst()
                                .orElse(null);
                return new CouponHint(a.refId(), templateId, true, a.amount());
            }
            if ("COUPON_TEMPLATE".equals(a.refType())) {
                return new CouponHint(null, a.refId(), false, a.amount());
            }
        }
        return null;
    }

    @Override
    public CartPriceView cart(Long userId, List<CartLineInput> lines) {
        List<PriceLine> selected = new ArrayList<>();
        for (CartLineInput l : lines) {
            if (l.selected()) {
                selected.add(PricingService.line(l.lineKey(), l.offerId(), l.planId(), l.quantity()));
            }
        }
        if (selected.isEmpty()) {
            Money zero = Money.zero();
            return new CartPriceView(zero, zero, zero, zero, List.of());
        }
        return summarize(pricing.price(PricingMode.CART, userId, selected, TradePricingInput.empty())
                .result());
    }

    static CartPriceView summarize(PriceResult r) {
        Money orderPromo = Money.zero();
        Money coupon = Money.zero();
        for (AmountDetail d : r.details()) {
            if (d.component() == AmountComponent.ORDER_PROMO) {
                orderPromo = orderPromo.minus(d.amount());
            } else if (d.component() == AmountComponent.COUPON) {
                coupon = coupon.minus(d.amount());
            }
        }
        return new CartPriceView(
                r.totals().item(),
                orderPromo,
                coupon,
                r.totals().item().minus(r.totals().discount()),
                List.of());
    }
}
