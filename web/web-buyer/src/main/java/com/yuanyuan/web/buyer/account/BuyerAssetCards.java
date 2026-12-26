package com.yuanyuan.web.buyer.account;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductBuyerApi.ProductCardView;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.user.api.UserTagApi;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 收藏、最近浏览与到货通知列表的商品卡片（用户、商家与权限：列表时批量取商品与价格，失效商品标灰；切片 U1，变更 iteration-5 #211）。
 * 直接读商品、价格、库存，不走搜索索引：下架的商品不在索引里，而这些列表正要显示它们。
 */
@Component
class BuyerAssetCards {

    /** 价格接口一次最多 200 个 offer。 */
    static final int MAX_CARDS = 200;

    private final ProductBuyerApi products;
    private final PriceQueryApi prices;
    private final StockQueryApi stocks;
    private final Clock clock;
    private final UserTagApi userTags;

    BuyerAssetCards(
            ProductBuyerApi products, PriceQueryApi prices, StockQueryApi stocks, Clock clock, UserTagApi userTags) {
        this.userTags = userTags;
        this.products = products;
        this.prices = prices;
        this.stocks = stocks;
        this.clock = clock;
    }

    record AssetMoney(String amount, String currency) {
        static AssetMoney of(Money m) {
            return m == null
                    ? null
                    : new AssetMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    /**
     * @param url 封禁的商品没有详情页，为空
     * @param available 产品 ACTIVE 且有在售 offer；否则买家端标灰
     * @param outOfStock 库存明确为无货（虚拟商品不在库存里，不算）
     * @param price 隐藏价格或没有有效价时为空
     */
    record BuyerAssetCard(
            String productId,
            String title,
            String mainImage,
            String brandName,
            String url,
            String offerId,
            AssetMoney price,
            AssetMoney strikePrice,
            boolean priceHidden,
            boolean available,
            boolean outOfStock) {}

    /** 不对该用户开放的商品（测试商品等）按不存在处理。 */
    boolean hidden(long productId, Long userId) {
        return products.hiddenProducts(List.of(productId), viewerTags(userId)).contains(productId);
    }

    /** @param userId 未登录为空：没有任何会员标 */
    private Set<String> viewerTags(Long userId) {
        return userId == null ? Set.of() : userTags.activeCodes(userId);
    }

    /** 顺序与入参一致；不存在的商品、草稿与不对该用户开放的商品不在结果中（最近浏览记录不校验商品，不能借此读到未发布的内容）。 */
    List<BuyerAssetCard> cards(List<Long> productIds, Long userId) {
        List<Long> ids = productIds.stream().distinct().limit(MAX_CARDS).toList();
        if (ids.isEmpty()) {
            return List.of();
        }
        Set<Long> hidden = products.hiddenProducts(ids, viewerTags(userId));
        List<ProductCardView> views = products.batchGetCards(ids).stream()
                .filter(c -> c.status() != ProductStatus.DRAFT && !hidden.contains(c.productId()))
                .toList();
        List<Long> offerIds = views.stream()
                .map(ProductCardView::defaultOfferId)
                .filter(Objects::nonNull)
                .toList();
        Map<Long, PriceQueryApi.EffectivePriceView> priceByOffer = offerIds.isEmpty()
                ? Map.of()
                : prices
                        .getEffectivePrices(new PriceQueryApi.EffectivePriceQuery(
                                offerIds.stream()
                                        .map(id -> new PriceQueryApi.OfferQty(id, Quantity.of(1)))
                                        .toList(),
                                clock.instant(),
                                null,
                                "WEB",
                                false))
                        .stream()
                        .collect(Collectors.toMap(
                                PriceQueryApi.EffectivePriceView::offerId, Function.identity(), (a, b) -> a));
        Map<Long, Boolean> inStock = offerIds.isEmpty()
                ? Map.of()
                : stocks.batchGetStock(offerIds).stream()
                        .collect(Collectors.toMap(
                                StockQueryApi.OfferStockView::offerId,
                                StockQueryApi.OfferStockView::inStock,
                                (a, b) -> a));
        return views.stream()
                .map(c -> {
                    Long offerId = c.defaultOfferId();
                    PriceQueryApi.EffectivePriceView p = offerId == null ? null : priceByOffer.get(offerId);
                    boolean showPrice = !c.priceHidden() && p != null;
                    return new BuyerAssetCard(
                            String.valueOf(c.productId()),
                            c.title(),
                            c.mainImage(),
                            c.brandName(),
                            c.status() == ProductStatus.BLOCKED ? null : c.url(),
                            offerId == null ? null : String.valueOf(offerId),
                            showPrice ? AssetMoney.of(p.unitPrice()) : null,
                            showPrice ? AssetMoney.of(p.strikePrice()) : null,
                            c.priceHidden(),
                            c.status() == ProductStatus.ACTIVE && c.onSale(),
                            offerId != null && Boolean.FALSE.equals(inStock.get(offerId)));
                })
                .toList();
    }
}
