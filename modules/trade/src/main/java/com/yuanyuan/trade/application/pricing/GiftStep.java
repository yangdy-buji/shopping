package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PromotionQuote;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.pricing.core.StepOrder;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.domain.SplitPlanner;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingFacts;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 35 GIFT：按营销 quote 的 giftLines 加 GIFT 行（单价 = 营销 unitValue 原价，等额 GIFT_PROMO 冲减由落账步骤写入），取赠品 offer 的下单快照；
 * 已拆单（CONFIRM / SUBMIT）时为赠品补做选仓预演并重新拆单：赠品优先与触发商品同仓（并入其分组），主商品仓赠品不足、库存另选了仓时
 * 赠品单独成组（OWN_GROUP，子单金额为 0；06-交易“拆单”附属行规则，专题 13-赠品“库存与履约”）。不可配送的赠品已在 30 从 quote 中去掉。
 *
 * <p>补充说明（专题 13-赠品“计价与入账”）：赠品“原价入账、再用等额 GIFT_PROMO 冲为 0”，而不是直接 0 元，原因是售后退主商品时需要知道
 * 赠品价值（退赠或扣回），税务也需要赠品原价与 100% 折扣分别申报。落账在 36 GiftPosting，本步只加行与归组；所有模式都执行。
 *
 * <p>为什么在这里预演赠品：SPLIT（20）时营销还没给出赠品，预拆单只含商品行；而提交时 sourceAndLock 把商品与赠品一起分配，
 * 主商品仓赠品不足时会把赠品另选仓。若计价仍把赠品并入主商品分组，落单比对必然判为换仓、买家重新确认后仍失败（iteration-4 #252）。
 * 这里用与 sourceAndLock 相同的请求形态（商品行 + 带主商品 offer 的赠品行）调 previewSourcing，库存先分商品、后分赠品，
 * 商品行的仓与 SPLIT 预演一致，所以商品分组与 30 已算好的运费不变，只可能多出赠品单独成组的分组。
 * 赠品不计入运费（30 运费按当时的分组行计算，赠品行尚未加入），单独成组的赠品分组运费为 0、只提供标准配送。
 */
@Component
public class GiftStep implements PriceStep {

    private static final Logger log = LoggerFactory.getLogger(GiftStep.class);

    private final OfferInternalApi offers;
    private final StockApi stock;
    private final FulfillmentApi fulfillment;
    private final SysConfig config;
    private final com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions;

    GiftStep(OfferInternalApi offers, StockApi stock, FulfillmentApi fulfillment, SysConfig config) {
        this(offers, stock, fulfillment, config, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    GiftStep(
            OfferInternalApi offers,
            StockApi stock,
            FulfillmentApi fulfillment,
            SysConfig config,
            com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions) {
        this.extensions = extensions;
        this.offers = offers;
        this.stock = stock;
        this.fulfillment = fulfillment;
        this.config = config;
    }

    @Override
    public int order() {
        return StepOrder.GIFT;
    }

    /**
     * 赠品行：按营销报价的赠品加 GIFT 行（行键用营销的 giftLineKey，单价取活动给出的赠品价值，不参与价格版本比对），挂在第一个触发行下；
     * 已拆单时先把赠品追加到触发行所在分组，再按赠品的预演仓重拆，重拆失败时保留追加后的分组。
     */
    @Override
    public void apply(PriceContext ctx) {
        TradePriceContext t = TradePriceContext.trade(ctx);
        List<PromotionQuote.GiftLine> gifts =
                ctx.promotionQuote().map(PromotionQuote::giftLines).orElse(List.of());
        if (gifts.isEmpty()) {
            return;
        }
        List<Long> missing = gifts.stream()
                .map(PromotionQuote.GiftLine::offerId)
                .distinct()
                .filter(id -> !t.facts().offers.containsKey(id))
                .toList();
        if (!missing.isEmpty()) {
            offers.batchGetOfferSnapshot(missing).forEach(v -> t.facts().offers.put(v.offerId(), v));
        }
        List<SplitGroup> groups = new ArrayList<>(ctx.groups());
        for (PromotionQuote.GiftLine g : gifts) {
            OfferSnapshotView o = t.facts().offers.get(g.offerId());
            String parent =
                    g.triggerLineKeys().isEmpty() ? null : g.triggerLineKeys().getFirst();
            PriceLine trigger = parent == null ? null : ctx.line(parent).orElse(null);
            // 行键用营销的 giftLineKey（提交时营销 lock / dropGift 也按它识别赠品行）；单价与标准价都取营销给出的 unitValue，
            // priceSource = GIFT、priceVersion = 0（赠品价值由活动决定，不参与价格版本比对）。快照缺失时卖家回落到触发行或自营卖家 1
            ctx.addLine(new PriceLine(
                    g.giftLineKey(),
                    o != null ? o.sellerId() : trigger == null ? 1L : trigger.sellerId(),
                    o != null ? o.productId() : 0L,
                    g.offerId(),
                    null,
                    ItemType.GIFT,
                    parent,
                    null,
                    o == null || o.saleMode() == null ? null : o.saleMode().name(),
                    g.promotionId(),
                    g.quantity(),
                    o != null
                            ? o.fulfillmentType()
                            : trigger == null ? FulfillmentType.PHYSICAL : trigger.fulfillmentType(),
                    o == null ? null : o.taxCode(),
                    o == null ? null : o.freightTemplateId(),
                    o == null ? null : o.weightLb(),
                    g.unitValue(),
                    g.unitValue(),
                    "GIFT",
                    0));
            // 先把赠品行追加到触发行所在分组（SplitGroup 不可变，重建一份）；未拆单（DISPLAY / CART）时 groups 为空，不归组。
            // 已拆单时下面 regroup 会按赠品的预演仓重拆，这一步是重拆失败时的退路
            for (int i = 0; i < groups.size(); i++) {
                SplitGroup sg = groups.get(i);
                if (parent != null
                        && sg.lineKeys().contains(parent)
                        && !sg.lineKeys().contains(g.giftLineKey())) {
                    List<String> keys = new ArrayList<>(sg.lineKeys());
                    keys.add(g.giftLineKey());
                    groups.set(i, withLines(sg, sg.shippingMethod(), List.copyOf(keys)));
                }
            }
        }
        if (groups.isEmpty()) {
            return;
        }
        List<SplitGroup> regrouped = regroup(t, groups);
        ctx.setGroups(regrouped != null ? regrouped : groups);
    }

    /**
     * 赠品选仓预演 + 重拆：按卖家把实物商品行与赠品行（带主商品 offer）一起预演，得到赠品的预演仓后用 {@link SplitPlanner} 重拆。
     * 返回 null 表示保持赠品并入主商品分组：没有实物赠品，或重拆改变了已有的商品分组（不应发生，记告警，运费已按旧分组算过）。
     */
    private List<SplitGroup> regroup(TradePriceContext t, List<SplitGroup> fallback) {
        TradePricingFacts facts = t.facts();
        Map<Long, List<PriceLine>> bySeller = new LinkedHashMap<>();
        boolean anyGift = false;
        for (PriceLine l : t.lines()) {
            if (l.fulfillmentType() == FulfillmentType.PHYSICAL && l.itemType() != ItemType.SERVICE) {
                bySeller.computeIfAbsent(l.sellerId(), k -> new ArrayList<>()).add(l);
                anyGift |= l.itemType() == ItemType.GIFT;
            }
        }
        if (!anyGift) {
            return null;
        }
        previewGifts(t, facts, bySeller);
        List<SplitGroup> groups;
        try {
            groups = SplitPlanner.split(
                    SplitStep.splitLines(t, facts, extensions),
                    t.input().shippingByGroup(),
                    config.getInt("trade.split.max-groups", 10));
        } catch (SplitPlanner.SplitInvariantException ex) {
            // 赠品单独成组后超过分组上限：保持赠品并入主商品分组（提交时若库存确把赠品分到别的仓，按换仓让买家重新确认）
            log.warn("gift regroup rejected, keep gifts with their main items: {}", ex.getMessage());
            return null;
        }
        Set<String> before = new HashSet<>();
        fallback.forEach(g -> before.add(g.groupKey()));
        Set<String> after = new HashSet<>();
        groups.forEach(g -> after.add(g.groupKey()));
        if (!after.containsAll(before)) {
            log.warn(
                    "gift regroup changed goods groups, keep gifts with their main items: before={}, after={}",
                    before,
                    after);
            return null;
        }
        return withOwnGiftGroups(t, facts, groups, before);
    }

    /** 按卖家预演含赠品的实物行，只把赠品行的预演仓记入计价事实。 */
    private void previewGifts(TradePriceContext t, TradePricingFacts facts, Map<Long, List<PriceLine>> bySeller) {
        String zip = t.shipTo() == null ? null : t.shipTo().zip();
        for (Map.Entry<Long, List<PriceLine>> e : bySeller.entrySet()) {
            if (e.getValue().stream().noneMatch(l -> l.itemType() == ItemType.GIFT)) {
                continue;
            }
            // 与提交时 sourceAndLock 的请求同形：商品行在前、赠品行在后（库存先分商品再分赠品）
            List<StockApi.PreviewLine> lines = new ArrayList<>();
            for (PriceLine l : e.getValue()) {
                lines.add(SplitStep.previewLine(t, l));
            }
            StockApi.PreviewSourcingResult r = stock.previewSourcing(new StockApi.PreviewSourcingQuery(
                    e.getKey(),
                    zip,
                    lines,
                    t.shipTo() == null ? null : t.shipTo().regionCode(),
                    facts.pickupWarehouse()));
            r.warehouses().forEach(w -> facts.warehouses.putIfAbsent(w.id(), w));
            // 只取赠品行的预演仓；商品行沿用 SPLIT 的预演（运费与分组已据此算出）
            List<PriceLine> giftLines = new ArrayList<>();
            List<StockApi.PreviewAllocation> giftAllocations = new ArrayList<>();
            for (int i = 0; i < e.getValue().size() && i < r.allocations().size(); i++) {
                if (e.getValue().get(i).itemType() == ItemType.GIFT) {
                    giftLines.add(e.getValue().get(i));
                    giftAllocations.add(r.allocations().get(i));
                }
            }
            SplitStep.recordPreview(
                    facts,
                    giftLines,
                    new StockApi.PreviewSourcingResult(
                            giftAllocations, r.warehouses(), r.allDeliverable(), r.split(), r.lowStock()));
        }
    }

    /** 重拆后的分组：原有商品分组照旧，新出现的赠品分组改为标准配送、运费选项只有标准配送并估算预计送达。 */
    private List<SplitGroup> withOwnGiftGroups(
            TradePriceContext t, TradePricingFacts facts, List<SplitGroup> groups, Set<String> before) {
        List<SplitGroup> out = new ArrayList<>();
        for (SplitGroup g : groups) {
            if (before.contains(g.groupKey())) {
                out.add(g);
                continue;
            }
            if (SplitPlanner.PICKUP.equals(g.shippingMethod())) {
                out.add(g);
                continue;
            }
            // 赠品单独成组：运费为 0（不参与 30 的运费计算），只提供标准配送；按其仓估算预计送达
            SplitGroup own = SplitPlanner.STANDARD.equals(g.shippingMethod())
                    ? g
                    : withLines(g, SplitPlanner.STANDARD, g.lineKeys());
            out.add(own);
            facts.shippingOptions.put(own.groupKey(), List.of(SplitPlanner.STANDARD));
            SplitStep.estimate(fulfillment, t, facts, own);
        }
        return out;
    }

    private static SplitGroup withLines(SplitGroup sg, String shippingMethod, List<String> lineKeys) {
        return new SplitGroup(
                sg.groupKey(),
                sg.sellerId(),
                sg.fulfillmentType(),
                sg.warehouseId(),
                sg.shipFromZip(),
                sg.shipFromState(),
                sg.deliveryBy(),
                shippingMethod,
                lineKeys);
    }
}
