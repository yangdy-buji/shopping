package com.yuanyuan.product.application.offer;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.product.application.price.PricedOfferLookup;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** 价格子域的 offer 只读端口（PricedOfferLookup）由 offer 子域实现：价格子域不直接读 offer 表。 */
@Component
class PricedOfferLookupAdapter implements PricedOfferLookup {

    private final OfferMapper offers;
    private final ProductMapper products;

    PricedOfferLookupAdapter(OfferMapper offers, ProductMapper products) {
        this.offers = offers;
        this.products = products;
    }

    @Override
    public Map<Long, PricedOffer> find(Collection<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return Map.of();
        }
        return toMap(offers.selectByIds(offerIds));
    }

    @Override
    public Map<Long, PricedOffer> findByProducts(Collection<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Map.of();
        }
        return toMap(offers.selectList(
                new QueryWrapper<OfferRow>().in("product_id", productIds).orderByAsc("id")));
    }

    private Map<Long, PricedOffer> toMap(List<OfferRow> rows) {
        List<Long> productIds = rows.stream()
                .map(o -> o.productId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, Long> categoryByProduct = productIds.isEmpty()
                ? Map.of()
                : products.selectByIds(productIds).stream()
                        .filter(p -> p.categoryId != null)
                        .collect(Collectors.toMap(p -> p.id, p -> p.categoryId));
        Map<Long, PricedOffer> out = new LinkedHashMap<>();
        for (OfferRow o : rows) {
            out.put(
                    o.id,
                    new PricedOffer(
                            o.id,
                            o.productId,
                            o.sellerId,
                            o.status,
                            Boolean.TRUE.equals(o.giftOnly),
                            o.productId == null ? null : categoryByProduct.get(o.productId)));
        }
        return out;
    }
}
