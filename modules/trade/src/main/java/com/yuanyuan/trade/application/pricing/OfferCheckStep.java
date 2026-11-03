package com.yuanyuan.trade.application.pricing;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceContext;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceStep;
import com.yuanyuan.pricing.core.StepOrder;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.product.api.ShipRestriction;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.TradePriceContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 3 OFFER_CHECK：批量取 offer 快照（OfferInternalApi），补全计价行的卖家、产品、履约类型、税码、运费模板与重量；
 * 校验在售、非 gift_only、一期可售（IN_STOCK）、不可售能力位、配送限制（州、PO Box、APO/FPO；一期不支持军邮地址）。
 * 设计调用的 saleMode().supportedInPhase1()、shipRestriction().blocks(shipTo) 在快照上不存在，在这里映射（变更 #17）。
 */
@Component
public class OfferCheckStep implements PriceStep {

    /** capFlags 位 2：不可售。 */
    static final long CAP_NOT_SELLABLE = 1L << 2;

    private final OfferInternalApi offers;

    OfferCheckStep(OfferInternalApi offers) {
        this.offers = offers;
    }

    @Override
    public int order() {
        return StepOrder.OFFER_CHECK;
    }

    @Override
    public void apply(PriceContext ctx) {
        TradePriceContext t = TradePriceContext.trade(ctx);
        List<Long> missing = ctx.lines().stream()
                .map(PriceLine::offerId)
                .distinct()
                .filter(id -> !t.facts().offers.containsKey(id))
                .toList();
        fetch(missing).forEach(v -> t.facts().offers.put(v.offerId(), v));
        ReceiverSnapshot receiver = t.input().receiver();
        for (PriceLine l : ctx.lines()) {
            OfferSnapshotView o = t.facts().offers.get(l.offerId());
            if (o == null) {
                ctx.warn(PriceWarnings.of(
                        PriceWarnings.OFFER_UNAVAILABLE, l.lineKey(), "This item is no longer available."));
                continue;
            }
            ctx.replaceLine(enrich(l, o));
            if (l.itemType() != ItemType.GOODS) {
                continue;
            }
            String code = verdict(o, receiver);
            if (code != null) {
                ctx.warn(PriceWarnings.of(code, l.lineKey(), message(code, receiver)));
            }
        }
    }

    List<OfferSnapshotView> fetch(List<Long> ids) {
        List<OfferSnapshotView> out = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += 200) {
            out.addAll(offers.batchGetOfferSnapshot(ids.subList(i, Math.min(ids.size(), i + 200))));
        }
        return out;
    }

    /** 不可购买的原因码；可购买为空。 */
    public static String verdict(OfferSnapshotView o, ReceiverSnapshot receiver) {
        if (o.offerStatus() != OfferStatus.ON_SHELF
                || o.productStatus() != ProductStatus.ACTIVE
                || (o.capFlags() & CAP_NOT_SELLABLE) != 0) {
            return PriceWarnings.OFFER_UNAVAILABLE;
        }
        if (o.giftOnly()) {
            return PriceWarnings.GIFT_ONLY;
        }
        if (o.saleMode() != SaleMode.IN_STOCK) {
            return PriceWarnings.SALE_MODE_UNSUPPORTED;
        }
        if (receiver != null
                && o.fulfillmentType() == FulfillmentType.PHYSICAL
                && blocks(o.shipRestriction(), receiver)) {
            return PriceWarnings.SHIP_RESTRICTED;
        }
        return null;
    }

    static boolean blocks(ShipRestriction r, ReceiverSnapshot to) {
        if (to.military()) {
            return true; // 一期不支持 APO/FPO 地址
        }
        if (r == null) {
            return false;
        }
        return (r.blockedStates() != null
                        && to.state() != null
                        && r.blockedStates().contains(to.state()))
                || (r.noPoBox() && to.poBox())
                || (r.noApoFpo() && to.military());
    }

    static String message(String code, ReceiverSnapshot receiver) {
        return switch (code) {
            case PriceWarnings.GIFT_ONLY -> "This item is only available as a gift.";
            case PriceWarnings.SALE_MODE_UNSUPPORTED -> "Pre-orders aren't supported yet.";
            case PriceWarnings.SHIP_RESTRICTED ->
                receiver != null && receiver.military()
                        ? "We can't ship to APO/FPO addresses yet."
                        : "This item can't be shipped to this address.";
            default -> "This item is no longer available.";
        };
    }

    static PriceLine enrich(PriceLine l, OfferSnapshotView o) {
        return new PriceLine(
                l.lineKey(),
                o.sellerId(),
                o.productId(),
                o.offerId(),
                l.planId(),
                l.itemType(),
                l.parentLineKey(),
                l.serviceMode(),
                o.saleMode() == null ? null : o.saleMode().name(),
                l.giftPromotionId(),
                l.quantity(),
                o.fulfillmentType(),
                o.taxCode(),
                o.freightTemplateId(),
                o.weightLb(),
                l.unitPrice(),
                l.regularPrice(),
                l.priceSource(),
                l.priceVersion());
    }

    /** 快照按 id 取（供其他步骤与组装复用）。 */
    static Map<Long, OfferSnapshotView> index(List<OfferSnapshotView> list) {
        return list.stream()
                .collect(java.util.stream.Collectors.toMap(OfferSnapshotView::offerId, v -> v, (a, b) -> a));
    }
}
