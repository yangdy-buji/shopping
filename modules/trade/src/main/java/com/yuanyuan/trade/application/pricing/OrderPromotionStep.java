package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.FreightSplitter;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PriceWarning;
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
import com.yuanyuan.trade.domain.SplitPlanner;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingFacts;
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
 *
 * <p>为什么运费在这一步而不是设计中的 FreightStep（50）：营销的满包邮 / 运费券需要各分组的基础运费作为输入，必须在 quote 之前算出；
 * 运费的落账仍由 51 FreightPosting 完成（变更 iteration-2 #50）。DISPLAY / CART 不算运费（freights 为空），只做满减与券的预估。
 *
 * <p>对金额的影响（均由后续落账步骤写明细）：31 ORDER_PROMO（满减，营销按参与行 ITEM_PRICE 用 Allocator 分摊）、36 赠品原价与等额
 * GIFT_PROMO、41 COUPON（按“ITEM_PRICE + 已分摊满减”分摊）、51 FREIGHT（本步按重量分到分组的运费）、56 SHIPPING_PROMO。
 * 分摊由营销用 pricing-core Allocator 完成，SummaryStep 校验“各行分摊之和 = 优惠总额”（06-交易“计价流水线”分摊规则；专题 04 §4.4）。
 *
 * <p>quote 结果（含 quoteId、promotionVersionDigest）进入计价快照；SUBMIT 时 OrderPlacementService 以 {@code facts.quoteRequest}
 * 同一请求调营销 lock（幂等键父单号），活动或券变化由快照比对返回 TRADE_PRICE_CHANGED。本步对营销是只读试算，无副作用。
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
        // 运费只在 CONFIRM / SUBMIT 且已有收货地址时计算（依赖分组与收货地）
        if (ctx.mode().full() && ctx.shipTo() != null) {
            freights = freight(t);
        }
        QuoteRequest req = request(t, freights, Set.of());
        QuoteResult q = promotion.quote(req);
        // 营销不调库存：交易用 previewSourcing 判断营销选出的赠品在收货地能否发出，不能则告诉营销排除后重算一次，
        // 让营销有机会改选 N 选 M 中的其他赠品（专题 13-赠品“库存与履约”）。最多两次 quote，不循环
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
                                    q.promoCode().message(),
                                    q.promoCode().reason(),
                                    q.promoCode().messageKey(),
                                    q.promoCode().args()));
        }
        if (q.giftGroups() != null) {
            for (PromotionCalcApi.GiftGroup gg : q.giftGroups()) {
                boolean none = gg.options() == null
                        || gg.options().stream().noneMatch(PromotionCalcApi.GiftOptionView::available);
                // 赠品组没有任何可选项（送完或不可配送）：只提示 GIFT_UNAVAILABLE，不阻断下单（“赠品送完即止”）
                if (none
                        && gg.triggerLineKeys() != null
                        && !gg.triggerLineKeys().isEmpty()) {
                    ctx.warn(PriceWarnings.of(
                            PriceWarnings.GIFT_UNAVAILABLE, gg.triggerLineKeys().getFirst()));
                }
            }
        }
    }

    // ---------------------------------------------------------------- 运费

    /**
     * 计算各实物分组的基础运费并写入上下文（{@code setGroupFreight}），同时返回给营销 quote 的运费输入。
     *
     * <p>按“卖家 + 配送方 + 配送方式”汇总成一条运费查询：同一卖家因多仓拆出的分组只按运费模板收一次运费（多出的实际物流成本由卖家承担，
     * 06-交易“拆单”与 FreightStep 说明），再按重量用 Allocator 分摊到各分组落账——子单是运费、运费优惠、运费税与退款的落点。
     * 所有查询一次批量调用履约 calculateFreight。不可配送时该查询下的分组运费记 0，并发 UNDELIVERABLE（SUBMIT 阻断）。
     */
    private List<PromotionCalcApi.FreightGroup> freight(TradePriceContext t) {
        Map<String, List<SplitGroup>> byQuery = new LinkedHashMap<>();
        for (SplitGroup g : t.groups()) {
            // 服务方配送的分组不买面单、不收快递运费，配送费含在服务费内（iteration-5 #123）
            boolean provider = g.lineKeys().stream().anyMatch(t.facts().providerDelivery::containsKey);
            // 从门店出货不能去查运费模板（会得到“不可配送”），也不进包邮与运费券：自提不收运费（cn-#144），
            // 即时配送收门店按距离定的配送费（cn-#170）
            boolean fromStore = SplitPlanner.fromStore(g.shippingMethod());
            if (g.fulfillmentType() == FulfillmentType.PHYSICAL && !provider && !fromStore) {
                byQuery.computeIfAbsent(
                                g.sellerId() + ":" + g.deliveryBy() + ":" + g.shippingMethod(), k -> new ArrayList<>())
                        .add(g);
            }
        }
        instantFee(t);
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
                    // 服务行没有实物，不计运费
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
                    lines,
                    t.shipTo().regionCode()));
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
                String seller = "seller:" + groups.getFirst().sellerId();
                // 履约返回原因码与文案 key（price.warning.UNDELIVERABLE.noTemplate / serviceLevel / region / regionUnknown，
                // iteration-4 #272、#293），按 key 构造警告、接口层按 Locale 解析；只有自由英文（旧数据 / 替身）时原样转述
                t.warn(undeliverable(fq, seller));
                groups.forEach(g -> t.setGroupFreight(g.groupKey(), Money.zero(t.currency())));
                continue;
            }
            // 按分组总重量（weightLb × 数量）分摊，全 0 时平均：复用 pricing-core FreightSplitter（原内联实现与之同一口径，iteration-4 #285）。
            // 分组顺序决定尾差落点，SplitPlanner 的分组顺序是确定的，所以 CONFIRM 与 SUBMIT 结果一致
            Map<String, Money> parts = FreightSplitter.byWeight(fq.freight(), groups, t.lines());
            for (SplitGroup g : groups) {
                Money part = parts.get(g.groupKey());
                t.setGroupFreight(g.groupKey(), part);
                out.add(new PromotionCalcApi.FreightGroup(g.groupKey(), g.sellerId(), g.shippingMethod(), part));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- 营销

    /** 即时配送一趟收一次配送费，落在第一个分组；不能送时（已有阻断警告）为 0。 */
    private static void instantFee(TradePriceContext t) {
        TradePricingFacts.Instant i = t.facts().instant;
        Money fee = i == null || i.store() == null || i.store().fee() == null
                ? Money.zero(t.currency())
                : i.store().fee();
        for (SplitGroup g : t.groups()) {
            if (SplitPlanner.INSTANT.equals(g.shippingMethod())) {
                t.setGroupFreight(g.groupKey(), fee);
                fee = Money.zero(t.currency());
            }
        }
    }

    /**
     * 组装营销试算请求：GOODS 与 SERVICE 行（行金额 = 单价 × 数量，即 ITEM_PRICE），不含赠品行（赠品由营销按规则给出）与无价行；
     * 限时价行（priceSource = SALE）单独标记，供营销判断是否参与满减 / 用券。
     *
     * @param noStock 收货地不可配送的赠品 offer，营销据此排除
     */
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
                    // 圈品按行级生效标签（ScopeRule.tagCodes / excludeTagCodes，专题“模型扩展与打标”§6）
                    o == null || o.tags() == null
                            ? Set.of()
                            : Set.copyOf(o.tags().keySet())));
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
            // 找不到触发行时按一期自营卖家（seller_id = 1）预演；二期多商家时需改为从营销赠品行带出卖家
            long seller = trigger == null ? 1L : trigger.sellerId();
            bySeller.computeIfAbsent(seller, k -> new ArrayList<>())
                    .add(new StockApi.PreviewLine(
                            g.offerId(), g.quantity(), trigger == null ? null : trigger.offerId()));
        }
        Set<Long> out = new HashSet<>();
        for (Map.Entry<Long, List<StockApi.PreviewLine>> e : bySeller.entrySet()) {
            StockApi.PreviewSourcingResult r = stock.previewSourcing(new StockApi.PreviewSourcingQuery(
                    e.getKey(),
                    t.shipTo().zip(),
                    e.getValue(),
                    t.shipTo().regionCode(),
                    t.facts().storeWarehouse()));
            r.allocations().stream().filter(a -> !a.deliverable()).forEach(a -> out.add(a.offerId()));
        }
        return out;
    }

    /** 营销 api 的 QuoteResult → pricing-core 的 PromotionQuote（本库不能依赖营销模块）；行分摊 kind 与 AmountComponent 同名。 */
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

    /** 不可配送警告：无报价 → 默认 order 变体；履约给出文案 key → keyed；只有自由英文 → literal。 */
    static PriceWarning undeliverable(FulfillmentApi.FreightQuote fq, String lineKey) {
        if (fq != null && fq.undeliverableText() != null) {
            return PriceWarning.keyed(
                    PriceWarnings.UNDELIVERABLE,
                    lineKey,
                    PriceWarnings.isBlocking(PriceWarnings.UNDELIVERABLE),
                    fq.undeliverableText());
        }
        if (fq == null || fq.undeliverableReason() == null) {
            return PriceWarnings.variant(PriceWarnings.UNDELIVERABLE, lineKey, PriceWarnings.V_ORDER);
        }
        return PriceWarnings.literal(PriceWarnings.UNDELIVERABLE, lineKey, fq.undeliverableReason());
    }
}
