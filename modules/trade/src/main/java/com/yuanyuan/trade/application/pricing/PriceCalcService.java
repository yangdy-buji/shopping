package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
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
 * 营销真实规则（迭代 3）上线时与 PromotionChanged 失效一起加入（变更 #83）。—— 已实现：{@link DisplayPriceCache}（iteration-4 #332）。
 *
 * <p>现状补充（核心交易中文注释，iteration-4 #250）：迭代 3 起营销 quote 已接入真实规则，display 的 estimatedFinalPrice 已扣除满减与券；
 * 游客结果按 offer 缓存 60 秒（{@link DisplayPriceCache}），登录买家每次完整跑一遍 DISPLAY 计价（商品快照、取价、营销 quote）。
 * DISPLAY / CART 只跑到优惠券（不跑 LIMIT_CHECK、SPLIT、运费、TAX），无副作用。
 */
@Service
class PriceCalcService implements PriceCalcApi {

    private final PricingService pricing;
    private final DisplayPriceCache cache;
    private final DeliveryPreviewService delivery;
    private final ShippingPreviewService shipping;

    PriceCalcService(
            PricingService pricing,
            DisplayPriceCache cache,
            DeliveryPreviewService delivery,
            ShippingPreviewService shipping) {
        this.pricing = pricing;
        this.cache = cache;
        this.delivery = delivery;
        this.shipping = shipping;
    }

    @Override
    public ShippingPreviewView shippingPreview(List<ShippingPreviewLine> lines, String regionCode) {
        return shipping.preview(lines, regionCode);
    }

    @Override
    public DeliveryPreviewView deliveryPreview(long offerId, String zip, Quantity quantity) {
        return delivery.preview(offerId, zip, quantity);
    }

    /**
     * 详情页预估到手价：每个 offer 单独按单件计价（DISPLAY），满减门槛与券都按单件判断，不把多个商品合在一起凑单；
     * 用到的券映射为 CouponHint（已领券 claimed = true；可领未领的模板 claimed = false，前端展示“领券后约”与领取入口）。
     */
    @Override
    public List<DisplayPriceView> display(DisplayPriceQuery query) {
        List<DisplayPriceView> out = new ArrayList<>();
        boolean anonymous = query.userId() == null;
        for (Long offerId : query.offerIds()) {
            if (anonymous) {
                // 游客结果按 offer 缓存 60 秒（PriceChanged / PromotionChanged 失效，iteration-4 #332）
                java.util.Optional<DisplayPriceView> hit = cache.get(offerId);
                if (hit != null) {
                    hit.ifPresent(out::add);
                    continue;
                }
            }
            DisplayPriceView view = displayOne(offerId, query.userId());
            if (anonymous) {
                cache.put(offerId, view);
            }
            if (view != null) {
                out.add(view);
            }
        }
        return out;
    }

    /** 单个 offer 单件计价（DISPLAY）；无有效价返回 null。 */
    private DisplayPriceView displayOne(long offerId, Long userId) {
        List<PriceLine> lines = List.of(PricingService.line("d-" + offerId, offerId, null, Quantity.ONE));
        PricingService.Priced priced = pricing.price(PricingMode.DISPLAY, userId, lines, TradePricingInput.empty());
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
            // BasePriceStep 对无有效价的行写 0 价、版本 0 并告警；详情页不展示这种行
            if (lr.priceVersion() == 0 && lr.unitPrice().isZero()) {
                continue; // 无有效价格
            }
            // 单件计价，所以单价 − 行优惠（满减 + 券分摊）即单件到手价
            Money finalPrice = lr.unitPrice().minus(lr.discountAmount());
            return new DisplayPriceView(
                    lr.offerId(),
                    lr.regularPrice(),
                    lr.unitPrice(),
                    finalPrice,
                    tags,
                    hint,
                    lr.priceVersion(),
                    hint != null && !hint.claimed());
        }
        return null;
    }

    /**
     * 从营销试算结果中取第一张用到的商品券：refType = COUPON 为买家已领的券（claimed = true，模板 id 从券候选反查）；
     * COUPON_TEMPLATE 为营销按“可领未领”模板预估（claimed = false）。没有用券返回 null。
     */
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

    /**
     * 购物车小计（CART 模式）：只计已勾选行；不算运费与税。hints 为营销给出的按卖家凑单提示（满减差额，文案 key + 参数），
     * 与购物车页 CartViews 同一来源（{@link PromoNudges}，iteration-4 #331）。
     */
    @Override
    public CartPriceView cart(Long userId, List<CartLineInput> lines) {
        List<PriceLine> selected = new ArrayList<>();
        for (CartLineInput l : lines) {
            if (l.selected()) {
                selected.add(PricingService.line(l.lineKey(), l.offerId(), l.planId(), l.quantity()));
            }
        }
        if (selected.isEmpty()) {
            Money zero = Money.zero(SiteContext.currency());
            return new CartPriceView(zero, zero, zero, zero, List.of());
        }
        PricingService.Priced priced = pricing.price(PricingMode.CART, userId, selected, TradePricingInput.empty());
        return summarize(priced.result(), PromoNudges.sellerHints(priced));
    }

    static CartPriceView summarize(PriceResult r) {
        return summarize(r, List.of());
    }

    static CartPriceView summarize(PriceResult r, List<SellerPromoHint> hints) {
        Money orderPromo = Money.zero(SiteContext.currency());
        Money coupon = Money.zero(SiteContext.currency());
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
                hints);
    }
}
