package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.VariantOption;
import com.yuanyuan.trade.api.CartApi.CartOwner;
import com.yuanyuan.trade.api.CartApi.SpecOptionView;
import com.yuanyuan.trade.api.CartApi.SpecOptionsView;
import com.yuanyuan.trade.domain.OfferDisplay;
import com.yuanyuan.trade.domain.PriceWarnings;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 换规格候选：同族、同卖家的在售非赠品 offer，附有效价、库存与不可选原因。 */
@Component
class CartSpecOptions {

    private final CartCatalog catalog;
    private final OfferInternalApi offers;
    private final ProductBuyerApi products;
    private final CartWriter writer;

    CartSpecOptions(CartCatalog catalog, OfferInternalApi offers, ProductBuyerApi products, CartWriter writer) {
        this.catalog = catalog;
        this.offers = offers;
        this.products = products;
        this.writer = writer;
    }

    /**
     * 换规格候选：当前产品与其同族兄弟产品（变体）下、同一卖家的在售非赠品 offer，附有效价、是否有货、可买上限与不可选原因。
     * 候选范围与 {@code changeSku} 的校验一致（同族、同卖家），按 offerId 排序保证稳定。
     */
    SpecOptionsView specOptions(CartOwner owner, String lineKey) {
        CartChecks.validate(owner);
        CartModel m = writer.load(owner);
        CartModel.Line l = CartChecks.line(m, lineKey);
        List<OfferSnapshotView> current = offers.batchGetOfferSnapshot(List.of(l.offerId));
        if (current.isEmpty()) {
            return new SpecOptionsView(lineKey, 0, List.of());
        }
        OfferSnapshotView cur = current.getFirst();
        ProductBuyerApi.ProductDetailView detail = products.getProductDetail(cur.productId());
        List<Long> offerIds = new ArrayList<>();
        Map<Long, List<com.yuanyuan.trade.api.SaleAttr>> attrs = new LinkedHashMap<>();
        List<Long> productIds = new ArrayList<>();
        productIds.add(cur.productId());
        if (detail != null && detail.siblings() != null) {
            detail.siblings().stream()
                    .map(VariantOption::productId)
                    .filter(id -> id != cur.productId())
                    .forEach(productIds::add);
        }
        for (Long productId : productIds) {
            for (OfferSnapshotView o : offers.listOnShelfOffersByProduct(productId)) {
                if (o.sellerId() == cur.sellerId() && !o.giftOnly()) {
                    offerIds.add(o.offerId());
                    attrs.put(o.offerId(), OfferDisplay.saleAttrs(o));
                }
            }
        }
        CartCatalog.Facts facts = catalog.load(offerIds, owner.userId());
        List<SpecOptionView> options = new ArrayList<>();
        for (Long offerId : offerIds) {
            PriceQueryApi.EffectivePriceView p = facts.prices().get(offerId);
            String reason = facts.invalidReason(offerId);
            Quantity stockCap = facts.stockCap(offerId);
            options.add(new SpecOptionView(
                    offerId,
                    attrs.get(offerId),
                    p == null ? null : p.unitPrice(),
                    !PriceWarnings.OUT_OF_STOCK.equals(reason),
                    stockCap,
                    reason == null,
                    reason == null ? null : CartViews.reasonText(reason)));
        }
        options.sort(Comparator.comparing(SpecOptionView::offerId));
        return new SpecOptionsView(lineKey, cur.familyId(), options);
    }
}
