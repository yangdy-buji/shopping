package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CursorPage;
import com.yuanyuan.search.api.SearchApi.SearchQuery;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.application.SearchCatalogSource.FrontendCategory;
import com.yuanyuan.search.infrastructure.ItemSearcher;
import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import java.time.Clock;
import java.util.Collection;
import java.util.List;
import org.junit.jupiter.api.Test;

class SearchServiceTest {

    final ItemSearcher searcher = mock(ItemSearcher.class);
    final SearchCatalogSource source = new SearchCatalogSource() {
        @Override
        public List<ProductForIndex> getProductsForIndex(Collection<Long> productIds) {
            return List.of();
        }

        @Override
        public CursorPage<Long> listIndexableProductIds(String cursor, int limit) {
            return new CursorPage<>(List.of(), null);
        }

        @Override
        public List<FrontendCategory> frontendCategories() {
            return List.of(new FrontendCategory(1, null, "Kitchen", "kitchen", null, 1, List.of(10L)));
        }
    };
    final SearchService service = new SearchService(searcher, new CategoryCache(source, Clock.systemUTC()));

    static SearchQuery q(String keyword, Long category, int page, int size) {
        return new SearchQuery(keyword, category, null, null, null, null, false, null, null, null, page, size);
    }

    @Test
    void validatesPaging() {
        assertThatThrownBy(() -> service.search(q("a", null, 0, 10))).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.search(q("a", null, 1, 49))).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.search(q("a", null, 21, 48)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(SearchError.SEARCH_PAGE_TOO_DEEP.code()));
    }

    @Test
    void unknownCategoryIsEmptyWithoutQueryingTheIndex() {
        assertThat(service.search(q(null, 404L, 1, 24)).total()).isZero();
        verify(searcher, never()).search(any());
    }

    @Test
    void mapsOpenSearchOutageTo503() {
        when(searcher.search(any())).thenThrow(new OpenSearchUnavailableException("down"));
        assertThatThrownBy(() -> service.search(q("mug", 1L, 1, 24)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(SearchError.SEARCH_UNAVAILABLE.code()));
        assertThat(service.cardsByIds(List.of(1L))).isEmpty();
        assertThat(service.cardsByQuery("mug", null, null, 4)).isEmpty();
        assertThat(service.cardsByIds(List.of())).isEmpty();
    }

    @Test
    void similarItemsFiltersByBackendCategoryInStockAndExcludesTheCurrentFamily() {
        org.mockito.ArgumentCaptor<ItemSearcher.Criteria> criteria =
                org.mockito.ArgumentCaptor.forClass(ItemSearcher.Criteria.class);
        when(searcher.search(criteria.capture()))
                .thenReturn(
                        new ItemSearcher.Result(3, List.of(card(1, 100), card(2, 200), card(3, 300)), List.of(), null));
        assertThat(service.similarItems(10L, 200L, 2))
                .extracting(c -> c.familyId())
                .containsExactly(100L, 300L);
        assertThat(criteria.getValue().backendCategoryIds()).containsExactly(10L);
        assertThat(criteria.getValue().inStockOnly()).isTrue();
        assertThat(criteria.getValue().size()).isEqualTo(3);
        assertThat(service.similarItems(10L, 200L, 0)).isEmpty();
        assertThat(service.similarItems(10L, 200L, 48)).isEmpty();
        when(searcher.search(any())).thenThrow(new OpenSearchUnavailableException("down"));
        assertThat(service.similarItems(10L, 200L, 2)).isEmpty();
    }

    static com.yuanyuan.search.api.SearchApi.ItemCardView card(long productId, long familyId) {
        return new com.yuanyuan.search.api.SearchApi.ItemCardView(
                productId, familyId, "s", productId, "t", null, "b", null, null, false, 1, 1, true, false, List.of());
    }

    @Test
    void exposesTheCategoryTree() {
        assertThat(service.categoryTree())
                .singleElement()
                .satisfies(n -> assertThat(n.slug()).isEqualTo("kitchen"));
        assertThat(service.category(1)).isPresent();
    }
}
