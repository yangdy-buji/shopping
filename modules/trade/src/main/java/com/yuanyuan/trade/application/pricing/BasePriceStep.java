package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.StepOrder;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceView;
import com.yuanyuan.trade.domain.PriceWarnings;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 10 BASE_PRICE：按计价时刻取有效单价（PriceQueryApi.getEffectivePrices，带数量；SUBMIT 绕过缓存），写入计价行的单价、标准价、来源与版本；
 * 含在价内的服务单价记 0。设计的 batchEffectivePrice(offerIds, at, bypassCache) 在实现中为 getEffectivePrices(EffectivePriceQuery)（变更 #17）。
 * ITEM_PRICE 明细由落账步骤（shop-pricing-core）按单价 × 数量写入；赠品行单价由 GIFT 步骤按营销 unitValue 写入。
 *
 * <p>所有模式都执行。输入：OfferCheck 补全后的行；输出：行的 unitPrice / regularPrice / priceSource / priceVersion
 * （priceVersion 进入计价快照，SUBMIT 与 CONFIRM 比对，价格变动返回 TRADE_PRICE_CHANGED，原因 PRICE_CHANGED）。
 * 紧随其后的 11 ItemPricePosting 落账 ITEM_PRICE = 单价 × 数量（四舍五入到分，06-交易“数量精度预留”）。
 * SUBMIT 时 bypassCache = true：下单必须用价格模块的当前价，不能用缓存的旧价。
 */
@Component
public class BasePriceStep implements PriceStep {

    private final PriceQueryApi prices;

    BasePriceStep(PriceQueryApi prices) {
        this.prices = prices;
    }

    @Override
    public int order() {
        return StepOrder.BASE_PRICE;
    }

    @Override
    public void apply(PriceContext ctx) {
        List<PriceQueryApi.OfferQty> items = new ArrayList<>();
        for (PriceLine l : ctx.lines()) {
            // 已有单价的行跳过：赠品行的价值由营销给出、服务行或调用方已定价的行不重复取价
            if (l.unitPrice() == null) {
                items.add(new PriceQueryApi.OfferQty(l.offerId(), l.quantity()));
            }
        }
        if (items.isEmpty()) {
            return;
        }
        Map<Long, EffectivePriceView> byOffer = new HashMap<>();
        for (int i = 0; i < items.size(); i += 200) {
            prices.getEffectivePrices(new PriceQueryApi.EffectivePriceQuery(
                            items.subList(i, Math.min(items.size(), i + 200)),
                            ctx.at(),
                            null,
                            "WEB",
                            ctx.mode() == PricingMode.SUBMIT))
                    .forEach(v -> byOffer.put(v.offerId(), v));
        }
        Money zero = Money.zero(ctx.currency());
        for (PriceLine l : ctx.lines()) {
            if (l.unitPrice() != null) {
                continue;
            }
            EffectivePriceView p = byOffer.get(l.offerId());
            if (p == null) {
                // 无有效价（未设价或价格已过期）：按 0 价入账让流水线继续跑完以便展示，同时发阻断警告，SUBMIT 时拒绝下单
                ctx.warn(PriceWarnings.variant(PriceWarnings.OFFER_UNAVAILABLE, l.lineKey(), PriceWarnings.V_NO_PRICE));
                ctx.replaceLine(withPrice(l, zero, zero, "NONE", 0));
                continue;
            }
            // 含在价内的服务（offer_service.mode = INCLUDED）价格已包含在主商品里，服务行单价记 0，避免重复收费
            boolean included = "INCLUDED".equals(l.serviceMode());
            ctx.replaceLine(withPrice(
                    l,
                    included ? zero : p.unitPrice(),
                    p.regularPrice() == null ? p.unitPrice() : p.regularPrice(),
                    p.source(),
                    p.priceVersion()));
        }
    }

    static PriceLine withPrice(PriceLine l, Money unit, Money regular, String source, long version) {
        return new PriceLine(
                l.lineKey(),
                l.sellerId(),
                l.productId(),
                l.offerId(),
                l.planId(),
                l.itemType(),
                l.parentLineKey(),
                l.serviceMode(),
                l.saleMode(),
                l.giftPromotionId(),
                l.quantity(),
                l.fulfillmentType(),
                l.taxCode(),
                l.freightTemplateId(),
                l.weightLb(),
                unit,
                regular,
                source,
                version);
    }
}
