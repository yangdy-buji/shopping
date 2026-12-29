package com.yuanyuan.web.buyer.product;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.product.api.AttrDisplay;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.MediaView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceQueryApi.EffectivePriceView;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductBuyerApi.FamilyDetailView;
import com.yuanyuan.product.api.ProductBuyerApi.OfferBrief;
import com.yuanyuan.product.api.ProductBuyerApi.ProductDetailView;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.product.api.VariantOption;
import com.yuanyuan.product.api.WarrantyView;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProductPageAssemblerTest {

    static final Instant NOW = Instant.parse("2026-11-12T18:00:00Z");

    ProductStatus status = ProductStatus.ACTIVE;
    List<OfferBrief> briefs = new ArrayList<>();
    Map<Long, EffectivePriceView> priceRows = new HashMap<>();
    Map<Long, Boolean> stockRows = new HashMap<>();
    List<List<Long>> stockQueries = new ArrayList<>();
    Instant pricedAt;
    int shopLookups;

    final ProductBuyerApi products = new ProductBuyerApi() {
        @Override
        public ProductDetailView getProductDetail(long productId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FamilyDetailView getFamilyDetail(long familyId, Long productId, java.util.Set<String> viewerTags) {
            return new FamilyDetailView(detail(familyId), productId != null && productId == 11L);
        }

        @Override
        public List<FrontendCategoryNode> getFrontendCategoryTree() {
            return List.of();
        }

        @Override
        public java.util.Set<Long> hiddenProducts(
                java.util.Collection<Long> productIds, java.util.Set<String> viewerTags) {
            return java.util.Set.of();
        }

        @Override
        public List<ProductCardView> batchGetCards(List<Long> productIds) {
            return List.of();
        }
    };

    final PriceQueryApi prices = new PriceQueryApi() {
        @Override
        public List<EffectivePriceView> getEffectivePrices(EffectivePriceQuery query) {
            pricedAt = query.at();
            return query.items().stream()
                    .map(i -> priceRows.get(i.offerId()))
                    .filter(java.util.Objects::nonNull)
                    .toList();
        }

        @Override
        public Map<Long, ProductPriceSummaryView> getProductPriceSummaries(List<Long> productIds) {
            return Map.of();
        }

        @Override
        public Map<Long, Boolean> hasEffectivePrice(List<Long> offerIds, Instant at) {
            return Map.of();
        }
    };

    final StockQueryApi stocks = offerIds -> {
        stockQueries.add(offerIds);
        return offerIds.stream()
                .filter(stockRows::containsKey)
                .map(id -> new StockQueryApi.OfferStockView(
                        id, 11L, BigDecimal.ONE, BigDecimal.ZERO, stockRows.get(id), List.of()))
                .toList();
    };

    com.yuanyuan.common.model.CooperationMode sellerMode = com.yuanyuan.common.model.CooperationMode.SELF;

    final MerchantApi merchants = new MerchantApi() {
        @Override
        public SellerView getSeller(long sellerId) {
            return new SellerView(sellerId, "Self", "SELF", "ACTIVE", sellerMode);
        }

        @Override
        public ShopView getShop(long shopId) {
            shopLookups++;
            return new ShopView(shopId, 1L, "Yuanyuan Store", null, "ACTIVE");
        }

        @Override
        public List<StoreView> listStores(long sellerId, boolean activeOnly) {
            throw new UnsupportedOperationException("测试桩未实现：listStores");
        }

        @Override
        public List<StoreView> getStores(List<Long> storeIds) {
            throw new UnsupportedOperationException("测试桩未实现：getStores");
        }

        @Override
        public boolean canRedeemAt(long sellerId, long storeId) {
            throw new UnsupportedOperationException("测试桩未实现：canRedeemAt");
        }

        @Override
        public StoreView saveStore(SaveStoreCommand cmd) {
            throw new UnsupportedOperationException("测试桩未实现：saveStore");
        }
    };

    final List<String> similarQueries = new java.util.ArrayList<>();

    /** 搜索只用到同类推荐：返回一个可见价格的款与一个隐藏价格的款。 */
    final com.yuanyuan.search.api.SearchApi search = new com.yuanyuan.search.api.SearchApi() {
        @Override
        public SearchResultView search(SearchQuery query) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<CategoryNodeView> categoryTree() {
            return List.of();
        }

        @Override
        public List<SuggestItem> suggest(String prefix, int limit) {
            return List.of();
        }

        @Override
        public List<String> hotTerms(int limit) {
            return List.of();
        }

        @Override
        public void recordClick(String query) {}

        @Override
        public List<CategoryCrumb> categoryTrail(long backendCategoryId) {
            return backendCategoryId == 5
                    ? List.of(new CategoryCrumb(1, "Home", "home"), new CategoryCrumb(11, "Fans", "fans"))
                    : List.of();
        }

        @Override
        public java.util.Optional<byte[]> sitemapFile(String name) {
            return java.util.Optional.empty();
        }

        @Override
        public List<ItemCardView> similarItems(long categoryId, long excludeFamilyId, int limit) {
            similarQueries.add(categoryId + "/" + excludeFamilyId + "/" + limit);
            return List.of(
                    new ItemCardView(
                            21L,
                            88L,
                            "coolio-breeze",
                            31L,
                            "Breeze 6000",
                            null,
                            "Coolio",
                            com.yuanyuan.common.Money.usd("149.00"),
                            null,
                            false,
                            1,
                            1,
                            true,
                            false,
                            List.of(),
                            List.of("PHYSICAL")),
                    new ItemCardView(
                            22L,
                            89L,
                            "coolio-arctic",
                            32L,
                            "Arctic 5000",
                            null,
                            "Coolio",
                            com.yuanyuan.common.Money.usd("99.00"),
                            null,
                            true,
                            1,
                            1,
                            true,
                            false,
                            List.of(),
                            List.of("PHYSICAL")));
        }
    };

    /** 规格可售标记（#738）：默认在售变体都可售，个别用例改写。 */
    final com.yuanyuan.trade.api.CartApi cart = org.mockito.Mockito.mock(com.yuanyuan.trade.api.CartApi.class);

    {
        org.mockito.Mockito.when(cart.sellableProducts(
                        org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> {
                    Map<Long, Boolean> m = new java.util.LinkedHashMap<>();
                    List<Long> ids = inv.getArgument(0);
                    ids.forEach(id -> m.put(id, true));
                    return m;
                });
    }

    final com.yuanyuan.merchant.api.SellerOnboardingApi onboarding =
            org.mockito.Mockito.mock(com.yuanyuan.merchant.api.SellerOnboardingApi.class);

    final ProductPageAssembler assembler = new ProductPageAssembler(
            products,
            prices,
            stocks,
            merchants,
            search,
            Clock.fixed(NOW, ZoneOffset.UTC),
            org.mockito.Mockito.mock(com.yuanyuan.fulfillment.api.FulfillmentApi.class),
            cart,
            org.mockito.Mockito.mock(com.yuanyuan.user.api.UserTagApi.class),
            onboarding);

    ProductDetailView detail(long familyId) {
        return new ProductDetailView(
                11L,
                familyId,
                5L,
                "Breeze 8000 BTU Black",
                List.of(new MediaView(1L, "IMAGE", "https://img.example/a.jpg", "Front view", 0)),
                "https://img.example/main.jpg",
                3L,
                "Coolio",
                "00012345678905",
                "BRZ-8000",
                ProductType.GOODS,
                List.of(new AttrDisplay(
                        7L, "cooling_btu", "Cooling capacity", "BTU", "KEY", null, new BigDecimal("8000.00"), true)),
                List.of(new VariantAttr(9L, 91L, "Black")),
                List.of(new ProductBuyerApi.VariantDimension(9L, "Color")),
                List.of(
                        new VariantOption(
                                11L, "Black", List.of(new VariantAttr(9L, 91L, "Black")), "black", status, true),
                        new VariantOption(
                                12L,
                                "White",
                                List.of(new VariantAttr(9L, 92L, "White")),
                                "white",
                                ProductStatus.ACTIVE,
                                false)),
                new Compliance(new Compliance.Prop65(true, "CANCER", List.of("Lead")), null, null, null, null, null),
                "<p>Cool</p>",
                null,
                List.of("Unit", "Remote"),
                null,
                "black",
                "coolio-breeze",
                "/p/coolio-breeze-" + familyId,
                "/p/coolio-breeze-" + familyId + "?v=11",
                status,
                briefs);
    }

    static OfferBrief brief(long offerId, FulfillmentType fulfillment, boolean priceHidden, boolean cartDenied) {
        return brief(offerId, 1L, fulfillment, priceHidden, cartDenied);
    }

    static OfferBrief brief(
            long offerId, long sellerId, FulfillmentType fulfillment, boolean priceHidden, boolean cartDenied) {
        return new OfferBrief(
                offerId,
                sellerId,
                1L,
                null,
                ItemCondition.NEW,
                SaleMode.IN_STOCK,
                fulfillment,
                Map.of(),
                2,
                new ReturnPolicy(true, 30, false, "2026-11"),
                new WarrantyView(1L, "1-year limited", 365, "Parts", 1),
                List.of(),
                List.of(),
                priceHidden,
                cartDenied,
                false);
    }

    static EffectivePriceView price(
            long offerId, String unit, String source, String strike, String strikeType, Instant saleEndsAt) {
        return new EffectivePriceView(
                offerId,
                11L,
                Money.usd(unit),
                Money.usd("249.00"),
                source,
                4L,
                strike == null ? null : Money.usd(strike),
                strikeType,
                saleEndsAt,
                null);
    }

    @Test
    void assemblesProductPriceStockAndShopName() {
        Instant ends = Instant.parse("2026-11-20T08:00:00Z");
        briefs.add(brief(101L, FulfillmentType.PHYSICAL, false, false));
        priceRows.put(101L, price(101L, "199.00", "SALE", "249.00", "WAS_PRICE", ends));
        stockRows.put(101L, true);

        ProductPageView view = assembler.page(77L, 11L, null);

        assertThat(pricedAt).isEqualTo(NOW);
        assertThat(view.productId()).isEqualTo("11");
        assertThat(view.familyId()).isEqualTo("77");
        assertThat(view.availability()).isEqualTo("IN_STOCK");
        // 面包屑：后台类目 5 绑定的前台类目路径（id 一律字符串，变更 iteration-5 #810）
        assertThat(view.breadcrumbs())
                .containsExactly(
                        new ProductPageView.CategoryCrumb("1", "Home", "home"),
                        new ProductPageView.CategoryCrumb("11", "Fans", "fans"));
        assertThat(view.attrs().getFirst().number()).isEqualTo("8000");
        assertThat(view.attrs().getFirst().values()).isEmpty();
        assertThat(view.bulletPoints()).isEmpty();
        assertThat(view.prop65().warningType()).isEqualTo("CANCER");
        assertThat(view.variantDimensions())
                .extracting(ProductPageView.Dimension::name)
                .containsExactly("Color");
        assertThat(view.siblings())
                .extracting(ProductPageView.Sibling::url)
                .containsExactly("/p/coolio-breeze-77?v=11", "/p/coolio-breeze-77?v=12");
        // 不在售的变体不问可售判定，直接不可售
        assertThat(view.siblings())
                .extracting(ProductPageView.Sibling::sellable)
                .containsExactly(true, false);
        org.mockito.Mockito.verify(cart).sellableProducts(List.of(11L), null);
        ProductPageView.Offer o = view.offers().getFirst();
        assertThat(o.shopName()).isEqualTo("Yuanyuan Store");
        assertThat(o.purchasable()).isTrue();
        assertThat(o.price().unitPrice()).isEqualTo(new ProductPageView.MoneyView("199.00", "USD"));
        assertThat(o.price().strikePrice().amount()).isEqualTo("249.00");
        assertThat(o.price().strikeType()).isEqualTo("WAS_PRICE");
        assertThat(o.price().saleEndsAt()).isEqualTo(ends);
        assertThat(o.price().priceVersion()).isEqualTo("4");
        assertThat(o.returnPolicy().returnDays()).isEqualTo(30);
        assertThat(o.warranty().durationDays()).isEqualTo(365);
    }

    /** UAT E26：在售但加购判定不通过（缺货）的变体标为不可售，只给布尔不给数量。 */
    @Test
    void onSaleSiblingFailingAddVerdictIsNotSellable() {
        org.mockito.Mockito.when(cart.sellableProducts(List.of(11L), null)).thenReturn(Map.of(11L, false));
        briefs.add(brief(101L, FulfillmentType.PHYSICAL, false, false));
        priceRows.put(101L, price(101L, "199.00", "LIST", null, "NONE", null));
        stockRows.put(101L, false);

        ProductPageView view = assembler.page(77L, 11L, null);

        assertThat(view.siblings().getFirst().onSale()).isTrue();
        assertThat(view.siblings().getFirst().sellable()).isFalse();
    }

    @Test
    void ownProductsCarryNoSellerDisclosure() {
        briefs.add(brief(101L, FulfillmentType.PHYSICAL, false, false));
        ProductPageView.Offer o = assembler.page(77L, null, null).offers().getFirst();
        assertThat(o.seller()).isNull();
        assertThat(o.selfOperated()).isTrue();
        org.mockito.Mockito.verifyNoInteractions(onboarding);
    }

    @Test
    void onlyMarketplaceSellersAreNotSelfOperated() {
        briefs.add(brief(101L, 9L, FulfillmentType.PHYSICAL, false, false));
        org.mockito.Mockito.when(onboarding.disclosure(9L)).thenReturn(java.util.Optional.empty());
        sellerMode = com.yuanyuan.common.model.CooperationMode.CONSIGNMENT;
        assertThat(assembler.page(77L, null, null).offers().getFirst().selfOperated())
                .isTrue();
        sellerMode = com.yuanyuan.common.model.CooperationMode.MARKETPLACE;
        assertThat(assembler.page(77L, null, null).offers().getFirst().selfOperated())
                .isFalse();
    }

    @Test
    void hiddenPriceIsNotOutputButStaysPurchasable() {
        briefs.add(brief(101L, FulfillmentType.PHYSICAL, true, false));
        priceRows.put(101L, price(101L, "199.00", "LIST", null, "NONE", null));
        stockRows.put(101L, true);

        ProductPageView.Offer o = assembler.page(77L, null, null).offers().getFirst();

        assertThat(o.priceHidden()).isTrue();
        assertThat(o.price()).isNull();
        assertThat(o.purchasable()).isTrue();
    }

    @Test
    void outOfStockMissingStockRowNoPriceAndCartDenied() {
        briefs.add(brief(101L, FulfillmentType.PHYSICAL, false, false)); // 库存结果中没有 → 无货
        briefs.add(brief(102L, FulfillmentType.PHYSICAL, false, false)); // 有货但无有效价
        briefs.add(brief(103L, FulfillmentType.PHYSICAL, false, true)); // 不可加购
        stockRows.put(102L, true);
        stockRows.put(103L, true);
        priceRows.put(101L, price(101L, "10.00", "LIST", null, "NONE", null));
        priceRows.put(103L, price(103L, "10.00", "LIST", null, "NONE", null));

        ProductPageView view = assembler.page(77L, null, null);

        assertThat(view.offers()).extracting(ProductPageView.Offer::inStock).containsExactly(false, true, true);
        assertThat(view.offers()).noneMatch(ProductPageView.Offer::purchasable);
        assertThat(view.availability()).isEqualTo("OUT_OF_STOCK");
        assertThat(shopLookups).isEqualTo(1);
    }

    @Test
    void nonPhysicalOffersSkipStock() {
        briefs.add(brief(201L, FulfillmentType.VOUCHER, false, false));
        priceRows.put(201L, price(201L, "25.00", "LIST", "30.00", "NONE", null));

        ProductPageView view = assembler.page(77L, null, null);

        assertThat(stockQueries).isEmpty();
        assertThat(view.availability()).isEqualTo("IN_STOCK");
        ProductPageView.Price p = view.offers().getFirst().price();
        assertThat(p.strikePrice()).isNull();
        assertThat(p.saleEndsAt()).isNull();
    }

    @Test
    void allOffersOffShelfIsOutOfStockAndRetiredIsDiscontinued() {
        assertThat(assembler.page(77L, null, null).availability()).isEqualTo("OUT_OF_STOCK");
        assertThat(stockQueries).isEmpty();

        assertThat(assembler.page(77L, null, null).similar()).isEmpty();
        assertThat(similarQueries).isEmpty();

        status = ProductStatus.RETIRED;
        ProductPageView retired = assembler.page(77L, null, null);
        assertThat(retired.availability()).isEqualTo("DISCONTINUED");
        // 停产页同类推荐：同一后台类目、排除本款；隐藏价格的款不给价格
        assertThat(similarQueries).containsExactly("5/77/4");
        assertThat(retired.similar()).hasSize(2);
        assertThat(retired.similar().get(0).url()).isEqualTo("/p/coolio-breeze-88?v=21");
        assertThat(retired.similar().get(0).minPrice().amount()).isEqualTo("149.00");
        assertThat(retired.similar().get(1).minPrice()).isNull();
    }

    @Test
    void blockedIsGoneButRouteStillAnswers() {
        status = ProductStatus.BLOCKED;
        assertThatThrownBy(() -> assembler.page(77L, 11L, null))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("PRODUCT_GONE"));

        ProductPageView.Route r = assembler.route(77L, 11L, null);
        assertThat(r.status()).isEqualTo("BLOCKED");
        assertThat(r.requestedMatched()).isTrue();
        assertThat(r.familySlug()).isEqualTo("coolio-breeze");
        assertThat(assembler.route(77L, 999L, null).requestedMatched()).isFalse();
    }

    @Test
    void controllerParsesIdsAndSetsNoCache() {
        var http = org.mockito.Mockito.mock(jakarta.servlet.http.HttpServletRequest.class);
        ProductPageController c = new ProductPageController(assembler);
        var res = c.detail("77", "11", http);
        assertThat(res.getHeaders().getCacheControl()).isEqualTo("no-cache");
        assertThat(res.getBody().productId()).isEqualTo("11");
        assertThat(c.route("77", null, http).getHeaders().getCacheControl()).isEqualTo("no-cache");
        assertThat(ProductPageController.variant(" 12 ")).isEqualTo(12L);
        assertThat(ProductPageController.variant("abc")).isNull();
        assertThat(ProductPageController.variant("")).isNull();
        assertThatThrownBy(() -> ProductPageController.id("x"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("PRODUCT_FAMILY_NOT_FOUND"));
    }
}
