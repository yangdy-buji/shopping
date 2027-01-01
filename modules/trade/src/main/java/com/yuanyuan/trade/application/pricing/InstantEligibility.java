package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.unit.Units;
import com.yuanyuan.fulfillment.api.InstantApi;
import com.yuanyuan.fulfillment.api.InstantApi.InstantStore;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingFacts;
import com.yuanyuan.trade.domain.TradePricingInput.InstantTarget;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 这一单能不能同城即时配送（展示与提交同一判定，变更 cn-#170）：全部实物来自同一卖家、没有上门服务、商品都支持、没超重、到了起送价，
 * 且有门店在营业、送得到、配得齐货。取能送的门店里最近的一家。
 */
@Component
class InstantEligibility {

    /** “不支持即时配送”标签，后台标签页按款或按商品打。 */
    static final String NO_INSTANT = "plat.no_instant";

    private final InstantApi instants;
    private final StockApi stock;

    InstantEligibility(InstantApi instants, StockApi stock) {
        this.instants = instants;
        this.stock = stock;
    }

    /** 没有开通即时配送的门店、买家也没选过时返回空，页面不出现即时配送。有只能自提的商品时由调用方跳过。 */
    TradePricingFacts.Instant check(PriceContext ctx, Map<Long, List<PriceLine>> physicalBySeller) {
        TradePriceContext t = TradePriceContext.trade(ctx);
        InstantTarget to = t.input().instant();
        if (to == null || physicalBySeller.isEmpty()) {
            return null;
        }
        long seller = physicalBySeller.keySet().iterator().next();
        List<InstantStore> stores = instants.stores(seller, to.longitude(), to.latitude(), ctx.at());
        if (stores.isEmpty()) {
            return to.selected()
                    ? new TradePricingFacts.Instant(null, true, TradePricingFacts.Instant.STORE_UNAVAILABLE, List.of())
                    : null;
        }
        InstantStore nearest = stores.getFirst();
        if (physicalBySeller.size() > 1) {
            return no(to, nearest, TradePricingFacts.Instant.MULTIPLE_SELLERS);
        }
        if (ctx.lines().stream().anyMatch(l -> l.itemType() == ItemType.SERVICE)) {
            return no(to, nearest, TradePricingFacts.Instant.SERVICE_ITEMS);
        }
        List<PriceLine> goods = physicalBySeller.get(seller);
        List<String> excluded = goods.stream()
                .filter(l -> l.itemType() == ItemType.GOODS)
                .filter(l -> excluded(t.facts().offers.get(l.offerId())))
                .map(PriceLine::lineKey)
                .toList();
        if (!excluded.isEmpty()) {
            return new TradePricingFacts.Instant(
                    nearest, to.selected(), TradePricingFacts.Instant.ITEM_EXCLUDED, excluded);
        }
        if (weightKg(goods).compareTo(instants.maxWeightKg()) > 0) {
            return no(to, nearest, TradePricingFacts.Instant.TOO_HEAVY);
        }
        if (!to.address()) {
            return no(to, nearest, TradePricingFacts.Instant.NO_ADDRESS);
        }
        if (nearest.reason() != null) {
            return no(to, nearest, nearest.reason());
        }
        return pick(ctx, seller, goods, to, stores);
    }

    /** 从近到远找第一家到了起送价又配得齐货的；都不行时按最近一家说明原因。 */
    private TradePricingFacts.Instant pick(
            PriceContext ctx, long seller, List<PriceLine> goods, InstantTarget to, List<InstantStore> stores) {
        TradePricingFacts.Instant first = null;
        Money amount = amount(ctx, goods);
        for (InstantStore s : stores) {
            if (s.reason() != null) {
                break;
            }
            TradePricingFacts.Instant r;
            if (s.minAmount() != null && amount.compareTo(s.minAmount()) < 0) {
                r = no(to, s, TradePricingFacts.Instant.BELOW_MINIMUM);
            } else {
                List<String> shortLines = shortLines(ctx, seller, goods, s.warehouseId());
                r = new TradePricingFacts.Instant(
                        s,
                        to.selected(),
                        shortLines.isEmpty() ? null : TradePricingFacts.Instant.STOCK_SHORT,
                        shortLines);
            }
            if (r.reason() == null) {
                return r;
            }
            first = first == null ? r : first;
        }
        return first;
    }

    private List<String> shortLines(PriceContext ctx, long seller, List<PriceLine> goods, long warehouseId) {
        StockApi.PreviewSourcingResult r = stock.previewSourcing(new StockApi.PreviewSourcingQuery(
                seller,
                null,
                goods.stream().map(l -> SplitStep.previewLine(ctx, l)).toList(),
                null,
                warehouseId));
        List<String> out = new ArrayList<>();
        for (int i = 0; i < goods.size() && i < r.allocations().size(); i++) {
            if (!r.allocations().get(i).deliverable() && goods.get(i).itemType() == ItemType.GOODS) {
                out.add(goods.get(i).lineKey());
            }
        }
        return List.copyOf(out);
    }

    private static boolean excluded(OfferSnapshotView o) {
        return o != null && o.tags() != null && o.tags().containsKey(NO_INSTANT);
    }

    private static Money amount(PriceContext ctx, List<PriceLine> goods) {
        Money sum = Money.zero(ctx.currency());
        for (PriceLine l : goods) {
            if (l.itemType() == ItemType.GOODS && l.unitPrice() != null) {
                sum = sum.plus(l.unitPrice().times(l.quantity().value()));
            }
        }
        return sum;
    }

    private static BigDecimal weightKg(List<PriceLine> goods) {
        BigDecimal pounds = BigDecimal.ZERO;
        for (PriceLine l : goods) {
            BigDecimal w = SplitStep.weight(l.weightLb(), l.quantity());
            pounds = w == null ? pounds : pounds.add(w);
        }
        return Units.poundsToGrams(pounds).movePointLeft(3);
    }

    private static TradePricingFacts.Instant no(InstantTarget to, InstantStore store, String reason) {
        return new TradePricingFacts.Instant(store, to.selected(), reason, List.of());
    }
}
