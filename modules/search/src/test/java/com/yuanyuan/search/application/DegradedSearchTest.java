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

    @Test
    void mysqlFailureIsUnavailable() {
        when(source.searchCandidates(any(), any(), anyInt())).thenThrow(new RuntimeException("db down"));
        assertThatThrownBy(() -> degraded.search(q(null, 1, 24), "mug", null, List.of()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(SearchError.SEARCH_UNAVAILABLE.code()));
    }
}
