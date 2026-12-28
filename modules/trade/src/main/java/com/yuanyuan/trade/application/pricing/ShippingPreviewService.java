package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.api.PriceCalcApi.ShippingPreviewLine;
import com.yuanyuan.trade.api.PriceCalcApi.ShippingPreviewView;
import com.yuanyuan.trade.domain.PriceWarnings;
import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 中国站详情页与购物车的运费与预计送达试算（cn-#99）。与结算页同一口径、不锁库存：按卖家选仓预演 → 同一卖家、同一配送方合并计一次运费
 * （OrderPromotionStep 的归组规则，配送方式 STANDARD）→ 按预演仓估算送达，多仓取最晚。任何一件不可配送即整体不可配送并给原因。
 */
@Component
class ShippingPreviewService {

    private final OfferInternalApi offers;
    private final StockApi stock;
    private final FulfillmentApi fulfillment;
    private final Clock clock;

    ShippingPreviewService(OfferInternalApi offers, StockApi stock, FulfillmentApi fulfillment, Clock clock) {
        this.offers = offers;
        this.stock = stock;
        this.fulfillment = fulfillment;
        this.clock = clock;
    }

    private record Item(OfferSnapshotView offer, Quantity quantity) {}

    ShippingPreviewView preview(List<ShippingPreviewLine> lines, String regionCode) {
        Map<Long, OfferSnapshotView> snapshots =
                offers
                        .batchGetOfferSnapshot(lines.stream()
                                .map(ShippingPreviewLine::offerId)
                                .distinct()
                                .toList())
                        .stream()
                        .collect(Collectors.toMap(OfferSnapshotView::offerId, Function.identity(), (a, b) -> a));
        Map<Long, List<Item>> bySeller = new LinkedHashMap<>();
        for (ShippingPreviewLine l : lines) {
            OfferSnapshotView o = snapshots.get(l.offerId());
            if (o == null) {
                return undeliverable(
                        PriceWarnings.OFFER_UNAVAILABLE, MessageText.of("price.warning.OFFER_UNAVAILABLE"));
            }
            if (o.pickupOnly()) {
                return undeliverable(PriceWarnings.PICKUP_ONLY, MessageText.of("price.warning.PICKUP_ONLY.product"));
            }
            if (FulfillmentType.orPhysical(o.fulfillmentType()) == FulfillmentType.PHYSICAL) {
                bySeller.computeIfAbsent(o.sellerId(), k -> new ArrayList<>()).add(new Item(o, l.quantity()));
            }
        }
        if (bySeller.isEmpty()) {
            return new ShippingPreviewView(false, true, null, null, null, false, null, null, List.of(), null);
        }
        List<FulfillmentApi.EstimateWarehouse> warehouses = new ArrayList<>();
        List<FulfillmentApi.FreightQuery> queries = new ArrayList<>();
        for (Map.Entry<Long, List<Item>> e : bySeller.entrySet()) {
            if (!source(e.getKey(), e.getValue(), regionCode, warehouses)) {
                return undeliverable(PriceWarnings.UNDELIVERABLE, MessageText.of("price.warning.UNDELIVERABLE"));
            }
            Map<DeliveryBy, List<FulfillmentApi.FreightLine>> byDelivery = new EnumMap<>(DeliveryBy.class);
            for (Item i : e.getValue()) {
                byDelivery
                        .computeIfAbsent(SplitStep.deliveryBy(i.offer()), k -> new ArrayList<>())
                        .add(new FulfillmentApi.FreightLine(
                                i.offer().offerId(),
                                i.quantity(),
                                null,
                                i.offer().weightLb(),
                                i.offer().freightTemplateId()));
            }
            byDelivery.forEach((by, freightLines) -> queries.add(new FulfillmentApi.FreightQuery(
                    e.getKey() + ":" + by,
                    e.getKey(),
                    by,
                    null,
                    null,
                    DeliveryPreviewService.STANDARD,
                    freightLines,
                    regionCode)));
        }
        Money freight = Money.zero(SiteContext.currency());
        for (FulfillmentApi.FreightQuote q : fulfillment.calculateFreight(queries)) {
            if (!q.deliverable()) {
                return undeliverable(
                        PriceWarnings.UNDELIVERABLE,
                        q.undeliverableText() == null
                                ? MessageText.of("price.warning.UNDELIVERABLE")
                                : q.undeliverableText());
            }
            freight = freight.plus(q.freight());
        }
        FulfillmentApi.DeliveryEstimate est = fulfillment.estimateDelivery(new FulfillmentApi.EstimateDeliveryQuery(
                warehouses, null, DeliveryPreviewService.STANDARD, clock.instant(), regionCode));
        return new ShippingPreviewView(
                true,
                true,
                freight,
                est == null ? null : est.earliest(),
                est == null ? null : est.latest(),
                est != null && est.beforeCutoff(),
                null,
                null,
                List.of(),
                null,
                est == null ? null : est.carrierCode());
    }

    /** 一个卖家的选仓预演：每件商品的发货仓（商家配送按 offer 备货天数覆盖仓的备货天数）加入 warehouses；有不可配送的返回 false。 */
    private boolean source(
            long sellerId, List<Item> items, String regionCode, List<FulfillmentApi.EstimateWarehouse> warehouses) {
        StockApi.PreviewSourcingResult r = stock.previewSourcing(new StockApi.PreviewSourcingQuery(
                sellerId,
                null,
                items.stream()
                        .map(i -> new StockApi.PreviewLine(i.offer().offerId(), i.quantity(), null))
                        .toList(),
                regionCode));
        Map<Long, StockApi.WarehouseBrief> byId = r.warehouses().stream()
                .collect(Collectors.toMap(StockApi.WarehouseBrief::id, Function.identity(), (a, b) -> a));
        // 预分配与请求行按位置一一对应（同 SplitStep.recordPreview）
        for (int i = 0; i < items.size(); i++) {
            StockApi.PreviewAllocation a =
                    i < r.allocations().size() ? r.allocations().get(i) : null;
            StockApi.WarehouseBrief w =
                    a == null || !a.deliverable() || a.warehouseId() == null ? null : byId.get(a.warehouseId());
            if (w == null) {
                return false;
            }
            OfferSnapshotView o = items.get(i).offer();
            int handling = SplitStep.deliveryBy(o) == DeliveryBy.SELLER && o.handlingDays() != null
                    ? o.handlingDays()
                    : w.handlingDays();
            warehouses.add(new FulfillmentApi.EstimateWarehouse(
                    w.id(),
                    w.postalCode(),
                    w.timezone(),
                    w.cutoffTime(),
                    handling,
                    SplitStep.carrierEstimate(SplitStep.deliveryBy(o), w),
                    SplitStep.weight(o.weightLb(), items.get(i).quantity())));
        }
        return true;
    }

    private static ShippingPreviewView undeliverable(String code, MessageText text) {
        return new ShippingPreviewView(
                true,
                false,
                null,
                null,
                null,
                false,
                code,
                text.key(),
                text.args(),
                DefaultMessages.find(text).orElse(null));
    }
}
