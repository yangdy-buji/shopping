package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.config.SysConfig;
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
            if ("PHYSICAL".equals(l.fulfillmentType()) && l.itemType() != ItemType.SERVICE) {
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
                lines.add(new StockApi.PreviewLine(l.offerId(), l.quantity(), parentOffer));
            }
            StockApi.PreviewSourcingResult r =
                    stock.previewSourcing(new StockApi.PreviewSourcingQuery(e.getKey(), zip, lines));
            r.warehouses().forEach(w -> facts.warehouses.put(w.id(), w));
            facts.lowStock |= r.lowStock();
            for (StockApi.PreviewAllocation a : r.allocations()) {
                facts.previewWarehouse.put(a.offerId(), a.deliverable() ? a.warehouseId() : null);
            }
            for (PriceLine l : e.getValue()) {
                if (facts.previewWarehouse.get(l.offerId()) == null && l.itemType() == ItemType.GOODS) {
                    ctx.warn(PriceWarnings.of(
                            PriceWarnings.UNDELIVERABLE, l.lineKey(), "This item can't be delivered to this address."));
                }
            }
        }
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
                    l.fulfillmentType() == null ? "PHYSICAL" : l.fulfillmentType(),
                    deliveryBy(o),
                    wh,
                    w == null ? null : w.postalCode(),
                    w == null ? null : w.state()));
        }
        List<SplitGroup> groups = SplitPlanner.split(
                splitLines, t.input().shippingByGroup(), config.getInt("trade.split.max-groups", 10));
        ctx.setGroups(groups);
        for (SplitGroup g : groups) {
            boolean physical = "PHYSICAL".equals(g.fulfillmentType());
            facts.shippingOptions.put(g.groupKey(), physical ? SplitPlanner.PHYSICAL_METHODS : List.of());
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
    static String deliveryBy(OfferSnapshotView o) {
        if (o == null || o.deliveryModes() == null || o.deliveryModes().isEmpty()) {
            return "PLATFORM";
        }
        return "SELLER".equalsIgnoreCase(o.deliveryModes().getFirst()) ? "SELLER" : "PLATFORM";
    }
}
