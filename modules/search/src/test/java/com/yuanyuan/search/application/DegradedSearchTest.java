package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.search.api.SearchApi.SearchQuery;
import com.yuanyuan.search.api.SearchApi.SearchResultView;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.api.SortType;
import com.yuanyuan.search.domain.ItemDocument;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DegradedSearchTest {

    final SearchCatalogSource source = mock(SearchCatalogSource.class);
    final ProductIndexer indexer = mock(ProductIndexer.class);
    final DegradedSearch degraded = new DegradedSearch(source, indexer);

    static ItemDocument doc(long id, long family, String price, boolean inStock, boolean priceHidden, Long brand) {
        return new ItemDocument(
                id,
                family,
                "Title " + id,
                null,
                null,
                brand,
                "Acme",
                List.of(),
                List.of(),
                List.of(new ItemDocument.Attr(5, "Color", 50L, "Red", null)),
                new BigDecimal(price),
                new BigDecimal(price),
                new BigDecimal("99.00"),
                1,
                List.of(1L),
                id * 10,
                inStock,
                List.of(FulfillmentType.PHYSICAL),
                false,
                List.of(DeliveryBy.PLATFORM),
                id,
                null,
                0,
                null,
                List.of(),
                List.of(),
                priceHidden,
                "slug",
                List.of(),
                null,
                Instant.parse("2026-01-01T00:00:00Z").plusSeconds(id),
                List.of());
    }

    static SearchQuery q(SortType sort, int page, int size) {
        return new SearchQuery("mug", null, null, null, null, null, false, null, null, sort, page, size);
    }

    private SearchResultView run(SearchQuery q, ItemDocument... docs) {
        when(source.searchCandidates(any(), any(), anyInt())).thenReturn(List.of(1L));
        when(indexer.build(any())).thenReturn(List.of(docs));
        return degraded.search(q, q.keyword(), null, List.of());
    }

    @Test
    void flagsResultsAsDegradedWithoutFacets() {
        SearchResultView v = run(q(null, 1, 24), doc(1, 10, "5.00", true, false, 1L));
        assertThat(v.degraded()).isTrue();
        assertThat(v.facets()).isEmpty();
        assertThat(v.items())
                .singleElement()
                .satisfies(c -> assertThat(c.minPrice().amount()).isEqualByComparingTo("5.00"));
    }

    @Test
    void neverLeaksHiddenPrices() {
        SearchResultView v = run(q(null, 1, 24), doc(1, 10, "5.00", true, true, 1L));
        assertThat(v.items()).singleElement().satisfies(c -> {
            assertThat(c.priceHidden()).isTrue();
            assertThat(c.minPrice()).isNull();
            assertThat(c.minStrikePrice()).isNull();
        });
    }

    @Test
    void collapsesByFamilyWithTheSameRepresentativeRule() {
        SearchResultView v = run(
                q(null, 1, 24),
                doc(1, 10, "1.00", false, false, 1L),
                doc(2, 10, "9.00", true, false, 1L),
                doc(3, 10, "5.00", true, false, 1L));
        assertThat(v.total()).isEqualTo(1);
        assertThat(v.items()).singleElement().satisfies(c -> {
            assertThat(c.productId()).isEqualTo(3);
            assertThat(c.variantCount()).isEqualTo(3);
        });
    }

    @Test
    void sortsAndPages() {
        ItemDocument a = doc(1, 10, "3.00", true, false, 1L);
        ItemDocument b = doc(2, 20, "1.00", true, false, 1L);
        ItemDocument c = doc(3, 30, "2.00", true, false, 1L);
        assertThat(run(q(SortType.PRICE_ASC, 1, 2), a, b, c).items())
                .extracting(i -> i.productId())
                .containsExactly(2L, 3L);
        assertThat(run(q(SortType.PRICE_ASC, 2, 2), a, b, c).items())
                .extracting(i -> i.productId())
                .containsExactly(1L);
        assertThat(run(q(SortType.PRICE_DESC, 1, 3), a, b, c).items())
                .extracting(i -> i.productId())
                .containsExactly(1L, 3L, 2L);
        assertThat(run(q(SortType.NEWEST, 1, 3), a, b, c).items())
                .extracting(i -> i.productId())
                .containsExactly(3L, 2L, 1L);
        assertThat(run(q(SortType.RATING, 1, 3), a, b, c).items())
                .extracting(i -> i.productId())
                .containsExactly(1L, 2L, 3L);
        assertThat(run(q(SortType.RELEVANCE, 1, 3), a, b, c).items())
                .extracting(i -> i.productId())
                .containsExactly(3L, 2L, 1L);
        assertThat(run(q(null, 9, 3), a, b, c).items()).isEmpty();
    }

    @Test
    void appliesFiltersInMemory() {
        ItemDocument d = doc(1, 10, "5.00", false, false, null);
        assertThat(DegradedSearch.matches(
                        d, new SearchQuery(null, null, List.of(9L), null, null, null, false, null, null, null, 1, 1)))
                .isFalse();
        assertThat(DegradedSearch.matches(
                        d,
                        new SearchQuery(
                                null, null, null, new BigDecimal("6"), null, null, false, null, null, null, 1, 1)))
                .isFalse();
        assertThat(DegradedSearch.matches(
                        d,
                        new SearchQuery(
                                null, null, null, null, new BigDecimal("4"), null, false, null, null, null, 1, 1)))
                .isFalse();
        assertThat(DegradedSearch.matches(
                        d, new SearchQuery(null, null, null, null, null, null, true, null, null, null, 1, 1)))
                .isFalse();
        assertThat(DegradedSearch.matches(
                        d, new SearchQuery(null, null, null, null, null, null, false, "VOUCHER", null, null, 1, 1)))
                .isFalse();
        assertThat(DegradedSearch.matches(
                        d, new SearchQuery(null, null, null, null, null, null, false, null, "SELLER", null, 1, 1)))
                .isFalse();
        assertThat(DegradedSearch.matches(
                        d,
                        new SearchQuery(
                                null, null, null, null, null, Map.of(5L, List.of(51L)), false, null, null, null, 1, 1)))
                .isFalse();
        assertThat(DegradedSearch.matches(
                        d,
                        new SearchQuery(
                                null,
                                null,
                                null,
                                null,
                                null,
                                Map.of(5L, List.of(50L)),
                                false,
                                "PHYSICAL",
                                "PLATFORM",
                                null,
                                1,
                                1)))
                .isTrue();
    }

    @Test
    void hiddenFamiliesAreExcluded() {
        when(source.searchCandidates(any(), any(), anyInt())).thenReturn(List.of(1L));
        when(indexer.build(any())).thenReturn(List.of(doc(1, 10, "5.00", true, false, 1L)));
        assertThat(degraded.search(q(null, 1, 24), "mug", null, List.of(10L)).items())
                .isEmpty();
    }

    @Test
    void emptyCategoryMappingIsEmptyWithoutQuerying() {
        assertThat(degraded.search(q(null, 1, 24), "mug", List.of(), List.of()).total())
                .isZero();
    }

    /** 换掉圈品相关字段（后台类目路径、卖家、标签、履约类型），其余同 doc。 */
    static ItemDocument scoped(
            ItemDocument d, List<Long> categoryPath, List<Long> sellers, List<String> tags, FulfillmentType type) {
        return new ItemDocument(
                d.productId(),
                d.familyId(),
                d.title(),
                d.gtin(),
                d.modelNumber(),
                d.brandId(),
                d.brandName(),
                categoryPath,
                d.frontendCategoryIds(),
                d.attrs(),
                d.minPrice(),
                d.maxPrice(),
                d.minStrikePrice(),
                d.offerCount(),
                sellers,
                d.lowestOfferId(),
                d.inStock(),
                List.of(type),
                d.hasInstallService(),
                d.deliveryModes(),
                d.sales(),
                d.ratingAvg(),
                d.reviewCount(),
                d.ratingSort(),
                d.tags(),
                tags,
                d.priceHidden(),
                d.slug(),
                d.bulletPoints(),
                d.mainImage(),
                d.firstOnShelfTime(),
                d.suggestInputs());
    }

    /** 活动商品筛选（变更 iteration-5 #760）：降级查询在候选集内用与 OpenSearch 同一判定（PromotionScopeFilter.matches）。 */
    @Test
    void promotionScopeFiltersCandidatesLikeScopeMatcher() {
        ItemDocument inCategoryPath = scoped(
                doc(1, 1, "5.00", true, false, 7L),
                List.of(3L, 10L, 11L),
                List.of(1L),
                List.of(),
                FulfillmentType.PHYSICAL);
        ItemDocument byBrand = scoped(
                doc(2, 2, "6.00", true, false, 20L), List.of(4L), List.of(1L), List.of(), FulfillmentType.PHYSICAL);
        ItemDocument byTag = scoped(
                doc(3, 3, "7.00", true, false, 7L),
                List.of(4L),
                List.of(1L),
                List.of("plat.kitchen"),
                FulfillmentType.PHYSICAL);
        ItemDocument outOfScope = scoped(
                doc(4, 4, "8.00", true, false, 7L), List.of(4L), List.of(1L), List.of(), FulfillmentType.PHYSICAL);
        ItemDocument excludedProduct = scoped(
                doc(5, 5, "9.00", true, false, 20L), List.of(4L), List.of(1L), List.of(), FulfillmentType.PHYSICAL);
        ItemDocument excludedTag = scoped(
                doc(6, 6, "9.50", true, false, 20L),
                List.of(4L),
                List.of(1L),
                List.of("plat.final_sale"),
                FulfillmentType.PHYSICAL);
        ItemDocument otherSeller = scoped(
                doc(7, 7, "4.00", true, false, 20L), List.of(4L), List.of(2L), List.of(), FulfillmentType.PHYSICAL);
        ItemDocument voucher = scoped(
                doc(8, 8, "3.00", true, false, 20L), List.of(4L), List.of(1L), List.of(), FulfillmentType.VOUCHER);
        ItemDocument byProduct = scoped(
                doc(9, 9, "2.00", true, false, 7L), List.of(4L), List.of(1L), List.of(), FulfillmentType.PHYSICAL);
        com.yuanyuan.search.domain.PromotionScopeFilter promo = new com.yuanyuan.search.domain.PromotionScopeFilter(
                42L,
                "Save $10 on $150+",
                1L,
                java.util.Set.of("PHYSICAL"),
                true,
                java.util.Set.of(10L),
                java.util.Set.of(20L),
                java.util.Set.of(9L),
                java.util.Set.of("plat.kitchen"),
                java.util.Set.of(5L),
                java.util.Set.of("plat.final_sale"));
        when(source.searchCandidates(any(), any(), anyInt())).thenReturn(List.of(1L));
        when(indexer.build(any()))
                .thenReturn(List.of(
                        inCategoryPath,
                        byBrand,
                        byTag,
                        outOfScope,
                        excludedProduct,
                        excludedTag,
                        otherSeller,
                        voucher,
                        byProduct));

        SearchResultView v = degraded.search(q(SortType.PRICE_ASC, 1, 24), null, null, List.of(), promo);

        assertThat(v.items()).extracting(c -> c.productId()).containsExactly(9L, 1L, 2L, 3L);
    }

    @Test
    void unrestrictedPromotionIsTheSellersWholeStore() {
        com.yuanyuan.search.domain.PromotionScopeFilter store = new com.yuanyuan.search.domain.PromotionScopeFilter(
                7L, "Free shipping", 1L, null, false, null, null, null, null, null, null);
        assertThat(store.matches(doc(1, 1, "5.00", true, false, 7L))).isTrue();
        assertThat(store.matches(scoped(
                        doc(2, 2, "5.00", true, false, 7L),
                        List.of(),
                        List.of(2L),
                        List.of(),
                        FulfillmentType.PHYSICAL)))
                .isFalse();
        // 有包含条件但换算后为空（圈的 offer 已下架）：不匹配任何商品，而不是退化为全店
        com.yuanyuan.search.domain.PromotionScopeFilter gone = new com.yuanyuan.search.domain.PromotionScopeFilter(
                8L, "Save", 1L, null, true, null, null, null, null, null, null);
        assertThat(gone.matches(doc(1, 1, "5.00", true, false, 7L))).isFalse();
    }

    @Test
    void mysqlFailureIsUnavailable() {
        when(source.searchCandidates(any(), any(), anyInt())).thenThrow(new RuntimeException("db down"));
        assertThatThrownBy(() -> degraded.search(q(null, 1, 24), "mug", null, List.of()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(SearchError.SEARCH_UNAVAILABLE.code()));
    }
}
