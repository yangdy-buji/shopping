package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.pricing.core.StepOrder;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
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
    private final SysConfig config;

    SplitStep(StockApi stock, FulfillmentApi fulfillment, SysConfig config) {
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
        String zip = ctx.shipTo() == null ? null : ctx.shipTo().zip();
        for (Map.Entry<Long, List<PriceLine>> e : physicalBySeller.entrySet()) {
            List<StockApi.PreviewLine> lines = new ArrayList<>();
            for (PriceLine l : e.getValue()) {
                Long parentOffer = l.parentLineKey() == null
                        ? null
                        : ctx.line(l.parentLineKey()).map(PriceLine::offerId).orElse(null);
                // 赠品行带上主商品 offer，库存据此优先把赠品放到主商品所在仓（同包裹发出），且赠品不参与“整单同仓”比较
                lines.add(new StockApi.PreviewLine(l.offerId(), l.quantity(), parentOffer));
            }
            StockApi.PreviewSourcingResult r =
                    stock.previewSourcing(new StockApi.PreviewSourcingQuery(e.getKey(), zip, lines));
            r.warehouses().forEach(w -> facts.warehouses.put(w.id(), w));
            facts.lowStock |= r.lowStock();
            // 注意：预分配按 offerId 记录（不是 lineKey），同一 offer 出现在多行（如主商品与同款赠品）时共用一个预演仓
            for (StockApi.PreviewAllocation a : r.allocations()) {
                facts.previewWarehouse.put(a.offerId(), a.deliverable() ? a.warehouseId() : null);
            }
            for (PriceLine l : e.getValue()) {
                // 只对 GOODS 行告警：赠品不可配送按“赠品送完即止”处理，不阻断主商品
                if (facts.previewWarehouse.get(l.offerId()) == null && l.itemType() == ItemType.GOODS) {
                    ctx.warn(PriceWarnings.of(PriceWarnings.UNDELIVERABLE, l.lineKey()));
                }
            }
        }
        // 全部行（含服务行、虚拟行）参与拆单：服务行没有仓，由 SplitPlanner 归到主商品分组
        List<SplitLine> splitLines = new ArrayList<>();
        for (PriceLine l : ctx.lines()) {
            OfferSnapshotView o = facts.offers.get(l.offerId());
            Long wh = facts.previewWarehouse.get(l.offerId());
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
                    w == null ? null : w.state()));
        }
        List<SplitGroup> groups = SplitPlanner.split(
                splitLines, t.input().shippingByGroup(), config.getInt("trade.split.max-groups", 10));
        ctx.setGroups(groups);
        for (SplitGroup g : groups) {
            boolean physical = g.fulfillmentType() == FulfillmentType.PHYSICAL;
            facts.shippingOptions.put(g.groupKey(), physical ? SplitPlanner.PHYSICAL_METHODS : List.of());
            // 预计送达按“分组发货仓 + 收货邮编 + 所选配送方式”估算；无仓（不可配送）或无地址时不估算
            if (physical && g.warehouseId() != null && zip != null) {
                StockApi.WarehouseBrief w = facts.warehouses.get(g.warehouseId());
                if (w != null) {
                    FulfillmentApi.DeliveryEstimate est =
                            fulfillment.estimateDelivery(new FulfillmentApi.EstimateDeliveryQuery(
                                    List.of(new FulfillmentApi.EstimateWarehouse(
                                            w.id(), w.postalCode(), w.timezone(), w.cutoffTime(), w.handlingDays())),
                                    zip,
                                    g.shippingMethod(),
                                    ctx.at()));
                    if (est != null) {
                        facts.estimates.put(
                                g.groupKey(),
                                new TradePricingFacts.Estimate(
                                        est.earliest(), est.latest(), est.beforeCutoff(), est.shipBy()));
                    }
                }
            }
        }
    }

    /** 配送方取 offer 的配送方式（第一个），缺省平台配送。 */
    static DeliveryBy deliveryBy(OfferSnapshotView o) {
        return o == null ? DeliveryBy.PLATFORM : DeliveryBy.fromModes(o.deliveryModes());
    }
}
