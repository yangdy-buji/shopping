package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.PickupApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.pricing.core.StepOrder;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.SplitPlanner;
import com.yuanyuan.trade.domain.SplitPlanner.SplitLine;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingFacts;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 20 SPLIT：按卖家调库存 previewSourcing（不锁库存，赠品与主商品同仓优先）得到预分配与库存紧张标记，再按拆单规则分组（{@link SplitPlanner}），
 * 记录各分组可选配送方式与预计送达（履约 estimateDelivery）。DISPLAY / CART 跳过。提交时以 sourceAndLock 的实际分配与预演比对（见提交流程）。
 * 赠品行此时尚未加入（营销在 30 才给出），赠品的预演与归组由 GiftStep（35）用本类的静态方法补做。
 *
 * <p>选仓规则（整单优先 → 就近分区 → 截单 → 覆盖天数 → 优先级 → 编号，拆仓上限）在库存模块 RuleChainSourcing，预演与实际预占走同一条
 * 规则链（04-库存“选仓（订单寻源）”“交互校验补充：选仓预演”）；交易只负责把实物行按卖家分批交给库存，再拿预分配仓拆单。
 * 输出：{@code ctx.setGroups}（后续运费 30、税 60 按分组计算）、{@code TradePricingFacts} 的 warehouses / previewWarehouse / lowStock /
 * shippingOptions / estimates。不改金额；不可配送的 GOODS 行发 UNDELIVERABLE（SUBMIT 阻断）。
 * 外部调用：库存 previewSourcing（只读、结果缓存 5 分钟）、履约 estimateDelivery；无副作用。
 */
@Component
public class SplitStep implements PriceStep {

    private final StockApi stock;
    private final FulfillmentApi fulfillment;
    /** “不支持到店自提”标签，后台标签页按款或按商品打（cn-#144）。 */
    static final String NO_PICKUP = "plat.no_pickup";

    private final SysConfig config;
    private final PickupApi pickups;
    private final InstantEligibility instants;
    private final com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions;

    SplitStep(
            StockApi stock,
            FulfillmentApi fulfillment,
            SysConfig config,
            com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions,
            PickupApi pickups,
            InstantEligibility instants) {
        this.instants = instants;
        this.pickups = pickups;
        this.extensions = extensions;
        this.stock = stock;
        this.fulfillment = fulfillment;
        this.config = config;
    }

    @Override
    public int order() {
        return StepOrder.SPLIT;
    }

    @Override
    public boolean enabledFor(PricingMode mode) {
        return mode.full();
    }

    @Override
    public void apply(PriceContext ctx) {
        TradePriceContext t = TradePriceContext.trade(ctx);
        TradePricingFacts facts = t.facts();
        Map<Long, List<PriceLine>> physicalBySeller = new LinkedHashMap<>();
        for (PriceLine l : ctx.lines()) {
            // 只把实物 GOODS / GIFT 行交给库存：服务行不占库存、误传库存会拒绝（INV_SERVICE_NOT_STOCKED），虚拟商品没有仓；
            // 选仓按卖家进行（每个卖家各自的仓与拆仓上限）
            if (l.fulfillmentType() == FulfillmentType.PHYSICAL && l.itemType() != ItemType.SERVICE) {
                physicalBySeller
                        .computeIfAbsent(l.sellerId(), k -> new ArrayList<>())
                        .add(l);
            }
        }
        facts.pickup = pickup(ctx, physicalBySeller);
        facts.pickupOnlyLines = physicalBySeller.values().stream()
                .flatMap(List::stream)
                .filter(l -> {
                    OfferSnapshotView o = facts.offers.get(l.offerId());
                    return o != null && o.pickupOnly();
                })
                .map(PriceLine::lineKey)
                .toList();
        if (!facts.pickupOnlyLines.isEmpty()) {
            pickupOnly(ctx, facts);
        } else if (facts.pickup != null && facts.pickup.selected() && facts.pickup.reason() != null) {
            ctx.warn(PriceWarnings.variant(PriceWarnings.PICKUP_UNAVAILABLE, null, facts.pickup.reason()));
        }
        // 只能自提的商品不出现即时配送
        facts.instant = facts.pickupOnlyLines.isEmpty() ? instants.check(ctx, physicalBySeller) : null;
        if (facts.instant != null && facts.instant.selected() && facts.instant.reason() != null) {
            ctx.warn(PriceWarnings.variant(PriceWarnings.INSTANT_UNAVAILABLE, null, facts.instant.reason()));
        }
        String zip = ctx.shipTo() == null ? null : ctx.shipTo().zip();
        for (Map.Entry<Long, List<PriceLine>> e : physicalBySeller.entrySet()) {
            List<StockApi.PreviewLine> lines = new ArrayList<>();
            for (PriceLine l : e.getValue()) {
                lines.add(previewLine(ctx, l));
            }
            StockApi.PreviewSourcingResult r = stock.previewSourcing(
                    new StockApi.PreviewSourcingQuery(e.getKey(), zip, lines, regionCode(ctx), facts.storeWarehouse()));
            r.warehouses().forEach(w -> facts.warehouses.put(w.id(), w));
            facts.lowStock |= r.lowStock();
            // 预分配与请求行按位置一一对应，按行（lineKey）记录：同一 offer 出现在多行时可能分到不同仓（iteration-4 #280）
            recordPreview(facts, e.getValue(), r);
            for (PriceLine l : e.getValue()) {
                // 只对 GOODS 行告警：赠品不可配送按“赠品送完即止”处理，不阻断主商品
                // 自提、即时配送缺货已由 PICKUP_UNAVAILABLE / INSTANT_UNAVAILABLE 说明，不再说“无法配送到此地址”
                if (facts.previewWarehouse.get(l.lineKey()) == null
                        && l.itemType() == ItemType.GOODS
                        && facts.storeWarehouse() == null
                        && !facts.pickupOnlyLines.contains(l.lineKey())) {
                    ctx.warn(PriceWarnings.of(PriceWarnings.UNDELIVERABLE, l.lineKey()));
                }
            }
        }
        // 全部行（含服务行、虚拟行）参与拆单：服务行没有仓，由 SplitPlanner 归到主商品分组
        List<SplitGroup> groups = SplitPlanner.split(
                splitLines(ctx, facts, extensions),
                t.input().shippingByGroup(),
                config.getInt("trade.split.max-groups", 10));
        ctx.setGroups(groups);
        for (SplitGroup g : groups) {
            boolean physical = g.fulfillmentType() == FulfillmentType.PHYSICAL;
            // 服务方配送的分组没有配送方式可选、不估算承运时效（日期由买家选的时段决定）
            boolean provider = g.lineKeys().stream().anyMatch(facts.providerDelivery::containsKey);
            // 从门店出货（自提、即时配送）也一样：何时能取、能送看门店的预计备好时间
            boolean fromStore = SplitPlanner.fromStore(g.shippingMethod());
            facts.shippingOptions.put(
                    g.groupKey(), physical && !provider && !fromStore ? SplitPlanner.physicalMethods() : List.of());
            if (!provider && !fromStore) {
                estimate(fulfillment, ctx, facts, g);
            }
        }
    }

    /** 只能自提的商品：选了自提且可以自提才放行，其余一律阻断（总开关关着、没有门店时也不能退回快递）。 */
    private static void pickupOnly(PriceContext ctx, TradePricingFacts facts) {
        TradePricingFacts.Pickup p = facts.pickup;
        if (p != null && p.selected() && p.reason() == null) {
            return;
        }
        String variant = p == null ? PriceWarnings.V_NO_STORE : p.reason();
        for (String key : facts.pickupOnlyLines) {
            ctx.warn(PriceWarnings.variant(PriceWarnings.PICKUP_ONLY, key, variant));
        }
    }

    /**
     * 这一单能不能到店自提（展示与提交同一判定，cn-#144）：全部实物来自同一卖家、没有上门服务、门店发货点配得齐全部实物商品。
     * 没有可自提的门店、买家也没选过时返回空，页面不出现自提。
     */
    private TradePricingFacts.Pickup pickup(PriceContext ctx, Map<Long, List<PriceLine>> physicalBySeller) {
        TradePriceContext t = TradePriceContext.trade(ctx);
        CheckoutSession.PickupChoice chosen = t.input().pickup();
        if (physicalBySeller.isEmpty()) {
            return null;
        }
        long seller = physicalBySeller.keySet().iterator().next();
        List<PickupApi.PickupStore> stores = pickups.stores(seller, ctx.at());
        if (stores.isEmpty() && chosen == null) {
            return null;
        }
        PickupApi.PickupStore store = chosen == null
                ? stores.getFirst()
                : stores.stream()
                        .filter(x -> x.storeId() == chosen.storeId())
                        .findFirst()
                        .orElse(null);
        if (store == null) {
            return new TradePricingFacts.Pickup(null, true, TradePricingFacts.Pickup.STORE_UNAVAILABLE, List.of());
        }
        boolean selected = chosen != null;
        if (physicalBySeller.size() > 1) {
            return new TradePricingFacts.Pickup(store, selected, TradePricingFacts.Pickup.MULTIPLE_SELLERS, List.of());
        }
        if (ctx.lines().stream().anyMatch(l -> l.itemType() == ItemType.SERVICE)) {
            return new TradePricingFacts.Pickup(store, selected, TradePricingFacts.Pickup.SERVICE_ITEMS, List.of());
        }
        List<PriceLine> goods = physicalBySeller.get(seller);
        List<String> excluded = goods.stream()
                .filter(l -> l.itemType() == ItemType.GOODS)
                .filter(l -> {
                    OfferSnapshotView o = t.facts().offers.get(l.offerId());
                    return o != null && o.tags() != null && o.tags().containsKey(NO_PICKUP);
                })
                .map(PriceLine::lineKey)
                .toList();
        if (!excluded.isEmpty()) {
            return new TradePricingFacts.Pickup(store, selected, TradePricingFacts.Pickup.ITEM_EXCLUDED, excluded);
        }
        StockApi.PreviewSourcingResult r = stock.previewSourcing(new StockApi.PreviewSourcingQuery(
                seller, null, goods.stream().map(l -> previewLine(ctx, l)).toList(), null, store.warehouseId()));
        List<String> shortLines = new ArrayList<>();
        for (int i = 0; i < goods.size() && i < r.allocations().size(); i++) {
            if (!r.allocations().get(i).deliverable() && goods.get(i).itemType() == ItemType.GOODS) {
                shortLines.add(goods.get(i).lineKey());
            }
        }
        return new TradePricingFacts.Pickup(
                store,
                selected,
                shortLines.isEmpty() ? null : TradePricingFacts.Pickup.STOCK_SHORT,
                List.copyOf(shortLines));
    }

    /** 预演请求行：附属行（赠品）带上主商品 offer，库存据此优先把赠品放到主商品所在仓（同包裹发出），且赠品不参与“整单同仓”比较。 */
    /** 中国站收货地址的区划代码（选仓按省份就近，cn-#35）；美国站为空。 */
    static String regionCode(PriceContext ctx) {
        return ctx.shipTo() == null ? null : ctx.shipTo().regionCode();
    }

    static StockApi.PreviewLine previewLine(PriceContext ctx, PriceLine l) {
        Long parentOffer = l.parentLineKey() == null
                ? null
                : ctx.line(l.parentLineKey()).map(PriceLine::offerId).orElse(null);
        // 送装一体：预演与实际锁仓带同一覆盖条件，否则每次提交都会因换仓回滚
        var kind = TradePriceContext.trade(ctx).facts().providerDelivery.get(l.lineKey());
        return new StockApi.PreviewLine(l.offerId(), l.quantity(), parentOffer, kind == null ? null : kind.name());
    }

    /** 预演结果按位置对应请求行，写入 lineKey → 仓（不可配送为空）。 */
    static void recordPreview(TradePricingFacts facts, List<PriceLine> lines, StockApi.PreviewSourcingResult r) {
        List<StockApi.PreviewAllocation> allocations = r.allocations();
        for (int i = 0; i < lines.size() && i < allocations.size(); i++) {
            StockApi.PreviewAllocation a = allocations.get(i);
            facts.previewWarehouse.put(lines.get(i).lineKey(), a.deliverable() ? a.warehouseId() : null);
        }
    }

    /**
     * 拆单输入：每个计价行带预演仓。赠品行没有预演仓（不可配送，提交时会按“送完即止”放弃）时跟随主商品仓，
     * 不为它单独建一个无仓分组。
     */
    static List<SplitLine> splitLines(PriceContext ctx, TradePricingFacts facts) {
        return splitLines(ctx, facts, null);
    }

    /** @param extensions 拆单规则（SplitRule）；为空时没有拆单维度（平台 SPI 计划 R4：大件规则在场景包里） */
    static List<SplitLine> splitLines(
            PriceContext ctx, TradePricingFacts facts, com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions) {
        List<SplitLine> splitLines = new ArrayList<>();
        for (PriceLine l : ctx.lines()) {
            OfferSnapshotView o = facts.offers.get(l.offerId());
            Long wh = facts.previewWarehouse.get(l.lineKey());
            if (wh == null && l.itemType() == ItemType.GIFT && l.parentLineKey() != null) {
                wh = facts.previewWarehouse.get(l.parentLineKey());
            }
            StockApi.WarehouseBrief w = wh == null ? null : facts.warehouses.get(wh);
            splitLines.add(new SplitLine(
                    l.lineKey(),
                    l.itemType(),
                    l.parentLineKey(),
                    l.sellerId(),
                    FulfillmentType.orPhysical(l.fulfillmentType()),
                    deliveryBy(o),
                    wh,
                    w == null ? null : w.postalCode(),
                    w == null ? null : w.state(),
                    facts.providerDelivery.containsKey(l.lineKey()),
                    l.itemType() != ItemType.GOODS ? null : com.yuanyuan.trade.domain.LineAttrs.splitTag(extensions, o),
                    facts.storeMethod()));
        }
        return splitLines;
    }

    /** 预计送达按“分组发货仓 + 收货邮编（中国站为收货省份） + 所选配送方式”估算；无仓（不可配送）或无地址时不估算。 */
    /** 可以用承运商给的预计送达（cn-#126）：平台配送，且由平台自营仓发出；三方仓、商家自有仓与供应商代发按仓到省份时效。 */
    static boolean carrierEstimate(DeliveryBy by, StockApi.WarehouseBrief w) {
        return DeliveryBy.orPlatform(by) == DeliveryBy.PLATFORM && "SELF_OPERATED".equals(w.type());
    }

    static java.math.BigDecimal weight(java.math.BigDecimal weightLb, com.yuanyuan.common.Quantity quantity) {
        return weightLb == null || quantity == null ? null : weightLb.multiply(quantity.value());
    }

    static void estimate(FulfillmentApi fulfillment, PriceContext ctx, TradePricingFacts facts, SplitGroup g) {
        String zip = ctx.shipTo() == null ? null : ctx.shipTo().zip();
        String region = regionCode(ctx);
        // 中国地址邮编选填，有区划代码就能按省份估算（cn-#99）
        if (g.fulfillmentType() != FulfillmentType.PHYSICAL
                || g.warehouseId() == null
                || (zip == null && region == null)) {
            return;
        }
        StockApi.WarehouseBrief w = facts.warehouses.get(g.warehouseId());
        if (w == null) {
            return;
        }
        FulfillmentApi.DeliveryEstimate est = fulfillment.estimateDelivery(new FulfillmentApi.EstimateDeliveryQuery(
                List.of(new FulfillmentApi.EstimateWarehouse(
                        w.id(),
                        w.postalCode(),
                        w.timezone(),
                        w.cutoffTime(),
                        w.handlingDays(),
                        carrierEstimate(g.deliveryBy(), w),
                        g.lineKeys().stream()
                                .map(ctx::line)
                                .flatMap(java.util.Optional::stream)
                                .map(l -> weight(l.weightLb(), l.quantity()))
                                .filter(java.util.Objects::nonNull)
                                .reduce(java.math.BigDecimal::add)
                                .orElse(null))),
                zip,
                g.shippingMethod(),
                ctx.at(),
                region));
        if (est != null) {
            facts.estimates.put(
                    g.groupKey(),
                    new TradePricingFacts.Estimate(
                            est.earliest(), est.latest(), est.beforeCutoff(), est.shipBy(), est.carrierCode()));
        }
    }

    /** 配送方取 offer 的配送方式（第一个），缺省平台配送。 */
    static DeliveryBy deliveryBy(OfferSnapshotView o) {
        return o == null ? DeliveryBy.PLATFORM : DeliveryBy.fromModes(o.deliveryModes());
    }
}
