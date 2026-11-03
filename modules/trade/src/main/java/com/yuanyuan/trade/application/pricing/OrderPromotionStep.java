package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.Allocator;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.PromotionQuote;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.pricing.core.StepOrder;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.promotion.api.LineType;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteRequest;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult;
import com.yuanyuan.promotion.api.QuoteMode;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingFacts;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 30 ORDER_PROMOTION：CONFIRM / SUBMIT 先按“卖家 + 配送方 + 配送方式”批量调履约 calculateFreight（一次调用），运费按重量分摊到其下各分组
 * （多仓不重复收费，shop-pricing-core Allocator），不在配送范围记 UNDELIVERABLE；再调营销 quote 一次（freights = 各分组基础运费），
 * 选中的赠品在收货地不可配送时带 unavailableGiftOfferIds 重新试算一次。结果映射为 pricing-core 的 PromotionQuote 写入上下文，
 * 满减 / 券 / 运费优惠的落账由纯计算步骤完成。营销规则由营销模块实现（迭代 3）；买家选券经 Selection 传入（AUTO 为空）。
 */
@Component
public class OrderPromotionStep implements PriceStep {

    private final FulfillmentApi fulfillment;
    private final PromotionCalcApi promotion;
    private final StockApi stock;

    OrderPromotionStep(FulfillmentApi fulfillment, PromotionCalcApi promotion, StockApi stock) {
        this.fulfillment = fulfillment;
        this.promotion = promotion;
        this.stock = stock;
    }

    @Override
    public int order() {
        return StepOrder.ORDER_PROMOTION;
    }

    @Override
    public void apply(PriceContext ctx) {
        TradePriceContext t = TradePriceContext.trade(ctx);
        List<PromotionCalcApi.FreightGroup> freights = List.of();
        if (ctx.mode().full() && ctx.shipTo() != null) {
            freights = freight(t);
        }
        QuoteRequest req = request(t, freights, Set.of());
        QuoteResult q = promotion.quote(req);
        Set<Long> noStock = unavailableGifts(t, q);
        if (!noStock.isEmpty()) {
            req = request(t, freights, noStock);
            q = promotion.quote(req);
        }
        t.facts().quoteRequest = req;
        t.facts().quoteResult = q;
        ctx.setPromotionQuote(map(q, ctx.currency()));
        if (q.promoCode() != null) {
            t.facts()
                    .promoOutcomes
                    .put(
                            q.promoCode().code(),
                            new TradePricingFacts.PromoOutcome(
                                    q.promoCode().code(),
                                    q.promoCode().valid(),
                                    q.promoCode().message()));
        }
        if (q.giftGroups() != null) {
            for (PromotionCalcApi.GiftGroup gg : q.giftGroups()) {
                boolean none = gg.options() == null
                        || gg.options().stream().noneMatch(PromotionCalcApi.GiftOptionView::available);
                if (none
                        && gg.triggerLineKeys() != null
                        && !gg.triggerLineKeys().isEmpty()) {
                    ctx.warn(PriceWarnings.of(
                            PriceWarnings.GIFT_UNAVAILABLE,
                            gg.triggerLineKeys().getFirst(),
                            "The free gift is no longer available."));
                }
            }
        }
    }

    // ---------------------------------------------------------------- 运费

    private List<PromotionCalcApi.FreightGroup> freight(TradePriceContext t) {
        Map<String, List<SplitGroup>> byQuery = new LinkedHashMap<>();
        for (SplitGroup g : t.groups()) {
            if (g.fulfillmentType() == FulfillmentType.PHYSICAL) {
                byQuery.computeIfAbsent(
                                g.sellerId() + ":" + g.deliveryBy() + ":" + g.shippingMethod(), k -> new ArrayList<>())
                        .add(g);
            }
        }
        if (byQuery.isEmpty()) {
            return List.of();
        }
        List<FulfillmentApi.FreightQuery> queries = new ArrayList<>();
        for (Map.Entry<String, List<SplitGroup>> e : byQuery.entrySet()) {
            SplitGroup first = e.getValue().getFirst();
            List<FulfillmentApi.FreightLine> lines = new ArrayList<>();
            for (SplitGroup g : e.getValue()) {
                for (String key : g.lineKeys()) {
                    PriceLine l = t.line(key).orElseThrow();
                    if (l.itemType() != ItemType.SERVICE) {
                        lines.add(new FulfillmentApi.FreightLine(
                                l.offerId(), l.quantity(), null, l.weightLb(), l.freightTemplateId()));
                    }
                }
            }
            queries.add(new FulfillmentApi.FreightQuery(
                    e.getKey(),
                    first.sellerId(),
                    first.deliveryBy(),
                    t.shipTo().state(),
                    t.shipTo().zip(),
                    first.shippingMethod(),
                    lines));
        }
        Map<String, FulfillmentApi.FreightQuote> quotes = new LinkedHashMap<>();
        for (FulfillmentApi.FreightQuote fq : fulfillment.calculateFreight(queries)) {
            quotes.put(fq.queryKey(), fq);
        }
        List<PromotionCalcApi.FreightGroup> out = new ArrayList<>();
        for (Map.Entry<String, List<SplitGroup>> e : byQuery.entrySet()) {
            FulfillmentApi.FreightQuote fq = quotes.get(e.getKey());
            List<SplitGroup> groups = e.getValue();
            if (fq == null || !fq.deliverable()) {
                String reason = fq == null || fq.undeliverableReason() == null
                        ? "This order can't be shipped to this address."
                        : fq.undeliverableReason();
                t.warn(PriceWarnings.of(
                        PriceWarnings.UNDELIVERABLE,
                        "seller:" + groups.getFirst().sellerId(),
                        reason));
                groups.forEach(g -> t.setGroupFreight(g.groupKey(), Money.zero(t.currency())));
                continue;
            }
            List<BigDecimal> weights = new ArrayList<>();
            for (SplitGroup g : groups) {
                BigDecimal w = BigDecimal.ZERO;
                for (String key : g.lineKeys()) {
                    PriceLine l = t.line(key).orElseThrow();
                    if (l.weightLb() != null) {
                        w = w.add(l.weightLb().multiply(l.quantity().value()));
                    }
                }
                weights.add(w);
            }
            if (weights.stream().allMatch(w -> w.signum() == 0)) {
                weights.replaceAll(w -> BigDecimal.ONE);
            }
            List<Money> parts = Allocator.allocate(fq.freight(), weights);
            for (int i = 0; i < groups.size(); i++) {
                SplitGroup g = groups.get(i);
                t.setGroupFreight(g.groupKey(), parts.get(i));
                out.add(new PromotionCalcApi.FreightGroup(
                        g.groupKey(), g.sellerId(), g.shippingMethod(), parts.get(i)));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- 营销

    private QuoteRequest request(TradePriceContext t, List<PromotionCalcApi.FreightGroup> freights, Set<Long> noStock) {
        List<PromotionCalcApi.QuoteLine> lines = new ArrayList<>();
        for (PriceLine l : t.lines()) {
            if (l.itemType() == ItemType.GIFT || l.unitPrice() == null) {
                continue;
            }
            OfferSnapshotView o = t.facts().offers.get(l.offerId());
            lines.add(new PromotionCalcApi.QuoteLine(
                    l.lineKey(),
                    l.sellerId(),
                    l.productId(),
                    l.offerId(),
                    o == null ? null : o.categoryId(),
                    null, // 品牌与类目路径由营销按 productId 自行补齐（变更 iteration-3 #62）
                    l.itemType() == ItemType.SERVICE ? LineType.SERVICE : LineType.GOODS,
                    l.parentLineKey(),
                    l.fulfillmentType(),
                    false,
                    "SALE".equals(l.priceSource()),
                    l.quantity(),
                    l.unitPrice().times(l.quantity().value()),
                    Set.of()));
        }
        PromotionCalcApi.ShipTo shipTo = t.shipTo() == null
                ? null
                : new PromotionCalcApi.ShipTo(
                        t.shipTo().country(), t.shipTo().state(), t.shipTo().zip());
        return new QuoteRequest(
                quoteMode(t.mode()),
                t.buyerId(),
                t.currency().getCurrencyCode(),
                t.at(),
                lines,
                freights,
                selection(t.input()),
                t.input().promoCode(),
                shipTo,
                new PromotionCalcApi.ClientContext(
                        t.input().deviceId(), t.input().clientIp()),
                noStock);
    }

    /** 槽位置空但处于 MANUAL 时传 0（没有 id 为 0 的券）：该槽位不用券、也不自动选回（专题 §4.3 REMOVE_COUPON）。 */
    static final long NO_COUPON = 0L;

    /** 选券模式 → 营销 Selection：AUTO 为空（营销自动选优）；NONE 不用券；MANUAL 按两个槽位。 */
    static PromotionCalcApi.Selection selection(com.yuanyuan.trade.domain.TradePricingInput in) {
        if (in == null || in.couponMode() == null || in.couponMode() == com.yuanyuan.trade.api.CouponMode.AUTO) {
            return null;
        }
        if (in.couponMode() == com.yuanyuan.trade.api.CouponMode.NONE) {
            return new PromotionCalcApi.Selection(null, null, true, java.util.Map.of());
        }
        return new PromotionCalcApi.Selection(
                in.itemCouponId() == null ? NO_COUPON : in.itemCouponId(),
                in.shippingCouponId() == null ? NO_COUPON : in.shippingCouponId(),
                false,
                java.util.Map.of());
    }

    static QuoteMode quoteMode(PricingMode m) {
        return switch (m) {
            case DISPLAY -> QuoteMode.DISPLAY;
            case CART -> QuoteMode.CART;
            case SUBMIT -> QuoteMode.SUBMIT;
            default -> QuoteMode.CONFIRM;
        };
    }

    /** 选中的赠品在收货地是否可配送（营销不调库存，由交易按 previewSourcing 判定）。 */
    private Set<Long> unavailableGifts(TradePriceContext t, QuoteResult q) {
        if (q.giftLines() == null
                || q.giftLines().isEmpty()
                || t.shipTo() == null
                || !t.mode().full()) {
            return Set.of();
        }
        Map<Long, List<StockApi.PreviewLine>> bySeller = new LinkedHashMap<>();
        for (PromotionCalcApi.GiftLine g : q.giftLines()) {
            PriceLine trigger =
                    g.triggerLineKeys() == null || g.triggerLineKeys().isEmpty()
                            ? null
                            : t.line(g.triggerLineKeys().getFirst()).orElse(null);
            long seller = trigger == null ? 1L : trigger.sellerId();
            bySeller.computeIfAbsent(seller, k -> new ArrayList<>())
                    .add(new StockApi.PreviewLine(
                            g.offerId(), g.quantity(), trigger == null ? null : trigger.offerId()));
        }
        Set<Long> out = new HashSet<>();
        for (Map.Entry<Long, List<StockApi.PreviewLine>> e : bySeller.entrySet()) {
            StockApi.PreviewSourcingResult r = stock.previewSourcing(
                    new StockApi.PreviewSourcingQuery(e.getKey(), t.shipTo().zip(), e.getValue()));
            r.allocations().stream().filter(a -> !a.deliverable()).forEach(a -> out.add(a.offerId()));
        }
        return out;
    }

    static PromotionQuote map(QuoteResult q, java.util.Currency currency) {
        List<PromotionQuote.LineAllocation> lines = new ArrayList<>();
        if (q.lineAllocations() != null) {
            for (PromotionCalcApi.LineAllocation a : q.lineAllocations()) {
                lines.add(new PromotionQuote.LineAllocation(
                        a.lineKey(),
                        AmountComponent.valueOf(a.kind().name()),
                        a.refType(),
                        a.refId() == null ? "" : String.valueOf(a.refId()),
                        a.amount(),
                        a.bearer() == null ? null : a.bearer().name(),
                        a.purpose() == null ? null : a.purpose().name()));
            }
        }
        List<PromotionQuote.GroupAllocation> groups = new ArrayList<>();
        if (q.freightAllocations() != null) {
            for (PromotionCalcApi.FreightAllocation f : q.freightAllocations()) {
                groups.add(new PromotionQuote.GroupAllocation(
                        f.groupKey(),
                        f.refType(),
                        f.refId() == null ? "" : String.valueOf(f.refId()),
                        f.amount(),
                        f.bearer() == null ? null : f.bearer().name()));
            }
        }
        List<PromotionQuote.GiftLine> gifts = new ArrayList<>();
        if (q.giftLines() != null) {
            for (PromotionCalcApi.GiftLine g : q.giftLines()) {
                gifts.add(new PromotionQuote.GiftLine(
                        g.giftLineKey(),
                        g.promotionId(),
                        g.offerId(),
                        g.quantity(),
                        g.unitValue(),
                        g.triggerLineKeys() == null ? List.of() : g.triggerLineKeys(),
                        g.bearer() == null ? null : g.bearer().name()));
            }
        }
        return new PromotionQuote(
                lines,
                groups,
                gifts,
                q.totalDiscount() == null ? Money.zero(currency) : q.totalDiscount(),
                q.quoteId(),
                q.promotionVersionDigest());
    }
}
