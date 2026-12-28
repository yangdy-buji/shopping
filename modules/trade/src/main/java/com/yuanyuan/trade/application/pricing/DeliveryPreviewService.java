package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.ShippingZoneQueryApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.api.PriceCalcApi.DeliveryPreviewView;
import com.yuanyuan.trade.domain.PriceWarnings;
import java.time.Clock;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 详情页按邮编预计送达（phase1-closeout A10，iteration-4 #334）。与结算页同一口径、不锁库存：
 * 配送限制（州、军邮）→ 选仓预演（{@code StockApi.previewSourcing}，与 SplitStep 共用 5 分钟预演缓存）→ 运费模板可达（calculateFreight，STANDARD）
 * → 预计送达（estimateDelivery，按预演仓；商家配送按 offer 备货天数覆盖仓的备货天数）。任何一步不可配送即返回原因，不再往下算。
 */
@Component
class DeliveryPreviewService {

    static final String STANDARD = "STANDARD";
    /** 军邮“州”代码（APO / FPO / DPO）：一期不支持（与 OfferCheckStep 一致）。 */
    static final Set<String> MILITARY_STATES = Set.of("AA", "AE", "AP");

    private final OfferInternalApi offers;
    private final StockApi stock;
    private final ShippingZoneQueryApi zones;
    private final FulfillmentApi fulfillment;
    private final Clock clock;

    DeliveryPreviewService(
            OfferInternalApi offers,
            StockApi stock,
            ShippingZoneQueryApi zones,
            FulfillmentApi fulfillment,
            Clock clock) {
        this.offers = offers;
        this.stock = stock;
        this.zones = zones;
        this.fulfillment = fulfillment;
        this.clock = clock;
    }

    /**
     * 商品详情页的配送预估（按邮编，数量缺省 1）：offer 不存在、军邮地址、州限售、无可发货仓、运费模板不可达时返回不可配送及原因；
     * 非实物商品不预估。否则按选中的仓（商家配送用 offer 的备货天数）与标准配送估算最早、最晚送达日及是否赶上截单。
     */
    DeliveryPreviewView preview(long offerId, String zip, Quantity quantity) {
        Quantity qty = quantity == null || !quantity.isPositive() ? Quantity.ONE : quantity;
        OfferSnapshotView o = offers.batchGetOfferSnapshot(List.of(offerId)).stream()
                .findFirst()
                .orElse(null);
        if (o == null) {
            return undeliverable(
                    offerId, PriceWarnings.OFFER_UNAVAILABLE, MessageText.of("price.warning.OFFER_UNAVAILABLE"));
        }
        if (FulfillmentType.orPhysical(o.fulfillmentType()) != FulfillmentType.PHYSICAL) {
            return new DeliveryPreviewView(offerId, false, true, null, null, false, null, null, List.of(), null);
        }
        if (o.pickupOnly()) {
            return undeliverable(
                    offerId, PriceWarnings.PICKUP_ONLY, MessageText.of("price.warning.PICKUP_ONLY.product"));
        }
        String state = zones.stateOfZip(zip);
        if (state != null && MILITARY_STATES.contains(state)) {
            return undeliverable(
                    offerId, PriceWarnings.SHIP_RESTRICTED, MessageText.of("price.warning.SHIP_RESTRICTED.military"));
        }
        if (o.shipRestriction() != null
                && o.shipRestriction().blockedStates() != null
                && state != null
                && o.shipRestriction().blockedStates().contains(state)) {
            return undeliverable(
                    offerId, PriceWarnings.SHIP_RESTRICTED, MessageText.of("price.warning.SHIP_RESTRICTED"));
        }
        StockApi.PreviewSourcingResult r = stock.previewSourcing(new StockApi.PreviewSourcingQuery(
                o.sellerId(), zip, List.of(new StockApi.PreviewLine(offerId, qty, null))));
        StockApi.PreviewAllocation a =
                r.allocations().isEmpty() ? null : r.allocations().getFirst();
        StockApi.WarehouseBrief w = a == null || !a.deliverable() || a.warehouseId() == null
                ? null
                : r.warehouses().stream()
                        .filter(x -> x.id() == a.warehouseId())
                        .findFirst()
                        .orElse(null);
        if (w == null) {
            return undeliverable(offerId, PriceWarnings.UNDELIVERABLE, MessageText.of("price.warning.UNDELIVERABLE"));
        }
        DeliveryBy by = SplitStep.deliveryBy(o);
        FulfillmentApi.FreightQuote fq = fulfillment
                .calculateFreight(List.of(new FulfillmentApi.FreightQuery(
                        "dp",
                        o.sellerId(),
                        by,
                        state,
                        zip,
                        STANDARD,
                        List.of(new FulfillmentApi.FreightLine(
                                offerId, qty, null, o.weightLb(), o.freightTemplateId())))))
                .stream()
                .findFirst()
                .orElse(null);
        if (fq == null || !fq.deliverable()) {
            MessageText text = fq == null || fq.undeliverableText() == null
                    ? MessageText.of("price.warning.UNDELIVERABLE")
                    : fq.undeliverableText();
            return undeliverable(offerId, PriceWarnings.UNDELIVERABLE, text);
        }
        // 商家配送按 offer 备货天数（有值时）覆盖仓的备货天数
        int handling = by == DeliveryBy.SELLER && o.handlingDays() != null ? o.handlingDays() : w.handlingDays();
        LocalTime cutoff = w.cutoffTime();
        FulfillmentApi.DeliveryEstimate est = fulfillment.estimateDelivery(new FulfillmentApi.EstimateDeliveryQuery(
                List.of(new FulfillmentApi.EstimateWarehouse(w.id(), w.postalCode(), w.timezone(), cutoff, handling)),
                zip,
                STANDARD,
                clock.instant()));
        return new DeliveryPreviewView(
                offerId,
                true,
                true,
                est == null ? null : est.earliest(),
                est == null ? null : est.latest(),
                est != null && est.beforeCutoff(),
                null,
                null,
                List.of(),
                null);
    }

    private static DeliveryPreviewView undeliverable(long offerId, String code, MessageText text) {
        return new DeliveryPreviewView(
                offerId,
                true,
                false,
                null,
                null,
                false,
                code,
                text.key(),
                text.args(),
                DefaultMessages.find(text).orElse(null));
    }
}
