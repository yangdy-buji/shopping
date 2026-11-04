package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.inventory.api.StockQueryApi.OfferStockView;
import com.yuanyuan.product.api.PriceQueryApi.ProductPriceSummaryView;
import com.yuanyuan.search.application.SearchCatalogSource.AttrValue;
import com.yuanyuan.search.application.SearchCatalogSource.FrontendCategory;
import com.yuanyuan.search.application.SearchCatalogSource.OfferForIndex;
import com.yuanyuan.search.application.SearchCatalogSource.ProductForIndex;
import com.yuanyuan.search.domain.ItemDocument;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ItemDocumentFactoryTest {

    static final CategoryTree TREE = new CategoryTree(List.of(
            new FrontendCategory(100, null, "Kitchen", "kitchen", null, 1, List.of(1L)),
            new FrontendCategory(101, 100L, "Drinkware", "drinkware", null, 1, List.of(11L))));

    static OfferForIndex offer(long id, boolean gift, boolean searchable, boolean priceHidden, Instant onShelf) {
        return new OfferForIndex(
                id,
                1,
                gift,
                searchable,
                priceHidden,
                FulfillmentType.PHYSICAL,
                List.of(DeliveryBy.PLATFORM),
                id == 2,
                onShelf);
    }

    static ProductForIndex product(String status, String type, List<OfferForIndex> offers) {
        return new ProductForIndex(
                10,
                5,
                status,
                type,
                "Steel Mug",
                "steel-mug",
                "012345",
                "M-1",
                7L,
                "Acme",
                List.of(1L, 11L),
                List.of(new AttrValue(501, "Color", 1L, "Red", null)),
                List.of("Keeps hot"),
                "https://i/1.jpg",
                offers);
    }

    static final ProductPriceSummaryView PRICE =
            new ProductPriceSummaryView(10, Money.usd("12.00"), Money.usd("15.00"), Money.usd("20.00"), 2, 2);

    static OfferStockView stock(long offerId, boolean inStock) {
        return new OfferStockView(offerId, 10, BigDecimal.ONE, BigDecimal.ZERO, inStock, List.of());
    }

    @Test
    void salesSumsEligibleOffersRecentUnits() {
        ProductForIndex p = product(
                "ACTIVE",
                "GOODS",
                List.of(
                        offer(1, false, true, false, null),
                        offer(2, false, true, false, null),
                        offer(3, true, true, false, null)));
        var price = new com.yuanyuan.product.api.PriceQueryApi.ProductPriceSummaryView(
                10, com.yuanyuan.common.Money.usd("9.00"), com.yuanyuan.common.Money.usd("9.00"), null, 1, 1);
        var doc = ItemDocumentFactory.build(
                p, price, java.util.Map.of(), TREE, null, java.util.Map.of(1L, 4L, 2L, 3L, 3L, 100L));
        assertThat(doc).isPresent();
        assertThat(doc.get().sales()).as("赠品专用 offer 不计").isEqualTo(7L);
        assertThat(ItemDocumentFactory.build(p, price, java.util.Map.of(), TREE)
                        .get()
                        .sales())
                .isZero();
    }

    @Test
    void buildsDocumentFromEligibleOffers() {
        Instant early = Instant.parse("2026-01-01T00:00:00Z");
        ProductForIndex p = product(
                "ACTIVE",
                "GOODS",
                List.of(
                        offer(1, false, true, false, Instant.parse("2026-02-01T00:00:00Z")),
                        offer(2, false, true, true, early),
                        offer(3, true, true, false, Instant.parse("2025-01-01T00:00:00Z")),
                        offer(4, false, false, false, null)));
        ItemDocument d = ItemDocumentFactory.build(p, PRICE, Map.of(1L, stock(1, false), 2L, stock(2, true)), TREE)
                .orElseThrow();
        assertThat(d.inStock()).isTrue();
        assertThat(d.minPrice()).isEqualByComparingTo("12.00");
        assertThat(d.maxPrice()).isEqualByComparingTo("15.00");
        assertThat(d.minStrikePrice()).isEqualByComparingTo("20.00");
        assertThat(d.lowestOfferId()).isEqualTo(2);
        // 代表 offer（最低价 offer 2）隐藏价格
        assertThat(d.priceHidden()).isTrue();
        assertThat(d.hasInstallService()).isTrue();
        // gift_only（offer 3）不参与首次上架时间
        assertThat(d.firstOnShelfTime()).isEqualTo(early);
        assertThat(d.frontendCategoryIds()).containsExactly(100L, 101L);
        assertThat(d.sellerIds()).containsExactly(1L);
        assertThat(d.deliveryModes()).containsExactly(DeliveryBy.PLATFORM);
        assertThat(d.attrs())
                .singleElement()
                .extracting(ItemDocument.Attr::attrName)
                .isEqualTo("Color");
        assertThat(d.suggestInputs()).containsExactly("Steel Mug", "Acme", "Mug");
        assertThat(d.ratingSort()).isEqualByComparingTo("0");
    }

    @Test
    void missingStockMeansOutOfStock() {
        ProductForIndex p = product("ACTIVE", "GOODS", List.of(offer(1, false, true, false, null)));
        assertThat(ItemDocumentFactory.build(p, PRICE, Map.of(), TREE)
                        .orElseThrow()
                        .inStock())
                .isFalse();
    }

    @Test
    void notIndexableCases() {
        List<OfferForIndex> ok = List.of(offer(1, false, true, false, null));
        assertThat(ItemDocumentFactory.build(null, PRICE, Map.of(), TREE)).isEmpty();
        assertThat(ItemDocumentFactory.build(product("RETIRED", "GOODS", ok), PRICE, Map.of(), TREE))
                .isEmpty();
        assertThat(ItemDocumentFactory.build(product("BLOCKED", "GOODS", ok), PRICE, Map.of(), TREE))
                .isEmpty();
        assertThat(ItemDocumentFactory.build(product("ACTIVE", "SERVICE", ok), PRICE, Map.of(), TREE))
                .isEmpty();
        assertThat(ItemDocumentFactory.build(product("ACTIVE", "GOODS", List.of()), PRICE, Map.of(), TREE))
                .isEmpty();
        assertThat(ItemDocumentFactory.build(
                        product("ACTIVE", "GOODS", List.of(offer(1, true, true, false, null))), PRICE, Map.of(), TREE))
                .isEmpty();
        assertThat(ItemDocumentFactory.build(
                        product("ACTIVE", "GOODS", List.of(offer(1, false, false, false, null))),
                        PRICE,
                        Map.of(),
                        TREE))
                .isEmpty();
        assertThat(ItemDocumentFactory.build(product("ACTIVE", "GOODS", ok), null, Map.of(), TREE))
                .isEmpty();
    }

    @Test
    void ratingSortIgnoresFewReviews() {
        assertThat(ItemDocumentFactory.ratingSort(new BigDecimal("4.5"), 4)).isEqualByComparingTo("0");
        assertThat(ItemDocumentFactory.ratingSort(new BigDecimal("4.5"), 5)).isEqualByComparingTo("4.5");
        assertThat(ItemDocumentFactory.ratingSort(null, 10)).isEqualByComparingTo("0");
    }
}
