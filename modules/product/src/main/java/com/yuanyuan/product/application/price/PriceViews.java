package com.yuanyuan.product.application.price;

import com.yuanyuan.product.api.PriceSellerApi.PriceLineView;
import com.yuanyuan.product.api.PriceSellerApi.ReferencePriceView;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.product.infrastructure.price.OfferPriceRow;
import com.yuanyuan.product.infrastructure.price.OfferReferencePriceRow;
import com.yuanyuan.product.infrastructure.price.PriceStore;

/** 行 → api 视图。 */
final class PriceViews {

    private PriceViews() {}

    static PriceLineView line(OfferPriceRow r) {
        return new PriceLineView(
                r.id,
                PriceType.valueOf(r.priceType),
                PriceStore.money(r.amount, r.currency),
                PriceStore.instant(r.startAt),
                PriceStore.instant(r.endAt),
                r.status,
                r.msrpVerifyStatus,
                r.evidenceRef,
                r.createdBy,
                r.approvedBy,
                PriceStore.instant(r.createdAt));
    }

    static ReferencePriceView reference(OfferReferencePriceRow r) {
        if (r == null) {
            return new ReferencePriceView(null, 0, 0, false, null, null);
        }
        return new ReferencePriceView(
                PriceStore.money(r.wasPrice, r.currency),
                r.wasDays,
                r.saleDays90,
                Boolean.TRUE.equals(r.wasEligible),
                PriceStore.money(r.msrp, r.currency),
                PriceStore.instant(r.computedAt));
    }
}
