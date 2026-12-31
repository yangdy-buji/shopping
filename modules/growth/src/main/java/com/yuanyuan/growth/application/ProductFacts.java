package com.yuanyuan.growth.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.api.StockQueryApi.OfferStockView;
import com.yuanyuan.inventory.api.StockQueryApi.WarehouseStockView;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceQuery;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceView;
import com.yuanyuan.product.api.PriceQueryApi.OfferQty;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductBuyerApi.ProductCardView;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.VariantOption;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 帖子引用商品的事实（只读 product、inventory 的 api）：标题、商品页、是否在售、当前售价与划线价、可售库存。
 * 可售库存 = 在售 offer（不含仅赠品）各仓 max(0, 可用 − 安全库存) 之和；库存结果里没有的 offer（服务类）按 0 计（宁严勿松）。
 */
@Component
class ProductFacts {

    /**
     * @param prices 在售 offer 的当前售价与划线价（文案金额只能等于其中之一）
     * @param strike 与 {@code price} 同一 offer 的划线价，没有为空
     * @param priceVaries 在售 offer 的售价不全相同
     * @param offerId {@code price} 对应的 offer
     */
    record Fact(
            long productId,
            String title,
            String url,
            boolean onSale,
            BigDecimal price,
            Set<BigDecimal> prices,
            BigDecimal sellable,
            long familyId,
            String image,
            BigDecimal strike,
            boolean priceVaries,
            Long offerId,
            int offerCount) {}

    private final ProductBuyerApi products;
    private final OfferInternalApi offers;
    private final PriceQueryApi priceQuery;
    private final StockQueryApi stock;
    private final Clock clock;

    ProductFacts(
            ProductBuyerApi products,
            OfferInternalApi offers,
            PriceQueryApi priceQuery,
            StockQueryApi stock,
            Clock clock) {
        this.products = products;
        this.offers = offers;
        this.priceQuery = priceQuery;
        this.stock = stock;
        this.clock = clock;
    }

    /** 按入参顺序；不存在的商品不在结果里。 */
    Map<Long, Fact> load(List<Long> productIds) {
        Map<Long, Fact> out = new LinkedHashMap<>();
        if (productIds == null || productIds.isEmpty()) {
            return out;
        }
        Map<Long, ProductCardView> cards = new LinkedHashMap<>();
        for (ProductCardView c : products.batchGetCards(productIds)) {
            cards.put(c.productId(), c);
        }
        // 限定受众的商品（如测试商品）不能出现在公开帖子里，按不存在处理
        cards.keySet().removeAll(products.hiddenProducts(productIds, Set.of()));
        Map<Long, List<OfferSnapshotView>> byProduct = new LinkedHashMap<>();
        List<Long> offerIds = new ArrayList<>();
        for (Long pid : productIds) {
            if (!cards.containsKey(pid)) {
                continue;
            }
            List<OfferSnapshotView> list = offers.listOnShelfOffersByProduct(pid).stream()
                    .filter(o -> !o.giftOnly())
                    .toList();
            byProduct.put(pid, list);
            list.forEach(o -> offerIds.add(o.offerId()));
        }
        Map<Long, EffectivePriceView> prices = new LinkedHashMap<>();
        Map<Long, OfferStockView> stocks = new LinkedHashMap<>();
        if (!offerIds.isEmpty()) {
            List<OfferQty> q = offerIds.stream()
                    .map(id -> new OfferQty(id, Quantity.of(1)))
                    .toList();
            priceQuery
                    .getEffectivePrices(new EffectivePriceQuery(q, clock.instant(), null, "WEB", false))
                    .forEach(p -> prices.put(p.offerId(), p));
            stock.batchGetStock(offerIds).forEach(s -> stocks.put(s.offerId(), s));
        }
        for (Long pid : productIds) {
            ProductCardView c = cards.get(pid);
            if (c == null) {
                continue;
            }
            List<OfferSnapshotView> list = byProduct.getOrDefault(pid, List.of());
            Set<BigDecimal> allowed = new LinkedHashSet<>();
            Set<BigDecimal> units = new HashSet<>();
            BigDecimal price = null;
            BigDecimal strike = null;
            Long offerId = null;
            BigDecimal sellable = BigDecimal.ZERO;
            for (OfferSnapshotView o : list) {
                EffectivePriceView p = prices.get(o.offerId());
                if (p != null && p.unitPrice() != null) {
                    allowed.add(p.unitPrice().amount());
                    units.add(p.unitPrice().amount().stripTrailingZeros());
                    if (p.strikePrice() != null) {
                        allowed.add(p.strikePrice().amount());
                    }
                    if (price == null || (c.defaultOfferId() != null && c.defaultOfferId() == o.offerId())) {
                        price = p.unitPrice().amount();
                        strike =
                                p.strikePrice() == null ? null : p.strikePrice().amount();
                        offerId = o.offerId();
                    }
                }
                OfferStockView s = stocks.get(o.offerId());
                if (s != null) {
                    for (WarehouseStockView w : s.byWarehouse()) {
                        BigDecimal free = nz(w.available()).subtract(nz(w.safetyStock()));
                        if (free.signum() > 0) {
                            sellable = sellable.add(free);
                        }
                    }
                }
            }
            boolean onSale = c.onSale() && c.status() == ProductStatus.ACTIVE && !list.isEmpty() && price != null;
            out.put(
                    pid,
                    new Fact(
                            pid,
                            c.title(),
                            c.url(),
                            onSale,
                            price,
                            allowed,
                            sellable,
                            c.familyId(),
                            c.mainImage(),
                            strike,
                            units.size() > 1,
                            offerId,
                            list.size()));
        }
        return out;
    }

    /** 同款里能在公开页面看到的在售规格（含自己，颜色、尺寸各是一个商品 id），按款的顺序；款已不可见时为空。 */
    List<Long> onSaleVariants(long familyId, long productId) {
        try {
            return products.getFamilyDetail(familyId, productId, Set.of()).detail().siblings().stream()
                    .filter(v -> v.onSale() && v.status() == ProductStatus.ACTIVE)
                    .map(VariantOption::productId)
                    .toList();
        } catch (BizException e) {
            if (e.errorCode() == ProductError.PRODUCT_FAMILY_NOT_FOUND) {
                return List.of();
            }
            throw e;
        }
    }

    /** offer 对应的商品 id（去重，按入参顺序；查不到的 offer 跳过）。 */
    List<Long> productsOfOffers(List<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<Long> out = new LinkedHashSet<>();
        for (OfferSnapshotView o : offers.batchGetOfferSnapshot(List.copyOf(new LinkedHashSet<>(offerIds)))) {
            out.add(o.productId());
        }
        return List.copyOf(out);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
