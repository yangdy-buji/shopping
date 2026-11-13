package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.search.api.SearchApi.ItemCardView;
import com.yuanyuan.search.api.SearchApi.SearchQuery;
import com.yuanyuan.search.api.SearchApi.SearchResultView;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.api.SortType;
import com.yuanyuan.search.domain.TermRuleSet;
import com.yuanyuan.search.infrastructure.ItemSearcher;
import com.yuanyuan.search.infrastructure.ItemSearcher.Criteria;
import com.yuanyuan.search.infrastructure.ItemSearcher.Result;
import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.Collection;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class SearchServiceTest {

    final ItemSearcher searcher = mock(ItemSearcher.class);
    final TermRuleCache rules = mock(TermRuleCache.class);
    final QueryStatRecorder stats = mock(QueryStatRecorder.class);
    final DegradedSearch degraded = mock(DegradedSearch.class);
    final SuggestService suggest = mock(SuggestService.class);
    final SitemapService sitemap = mock(SitemapService.class);
    final FeatureFlags flags = mock(FeatureFlags.class);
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
    final SearchService service = new SearchService(
            searcher,
            new CategoryCache(source, Clock.systemUTC()),
            rules,
            stats,
            degraded,
            suggest,
            sitemap,
            flags,
            SearchMetrics.noop());

    SearchServiceTest() {
        when(rules.match(anyString())).thenReturn(TermRuleSet.Applied.NONE);
    }

    static SearchQuery q(String keyword, Long category, int page, int size) {
        return new SearchQuery(keyword, category, null, null, null, null, false, null, null, null, page, size);
    }

    static Result result(long total, ItemCardView... cards) {
        return new Result(total, List.of(cards), List.of(), null);
    }

    static TermRuleSet.Applied applied(
            String redirect, boolean blocked, List<Long> pinned, List<Long> hidden, List<TermRuleSet.Boost> boosts) {
        return new TermRuleSet.Applied(redirect, blocked, pinned, hidden, boosts);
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
    void openSearchOutageFallsBackToDegradedSearch() {
        SearchResultView fallback = new SearchResultView(0, 1, 24, List.of(), List.of(), false, null, null, true);
        when(searcher.search(any())).thenThrow(new OpenSearchUnavailableException("down"));
        when(degraded.search(any(), eq("mug"), any(), any(), any())).thenReturn(fallback);
        assertThat(service.search(q("mug", 1L, 1, 24)).degraded()).isTrue();
        // 降级结果不进统计（零结果不可信）
        verify(stats, never()).recordSearch(anyString(), anyBoolean());
        // 首页楼层不降级，直接不展示
        assertThat(service.cardsByIds(List.of(1L))).isEmpty();
        assertThat(service.cardsByQuery("mug", null, null, 4)).isEmpty();
        assertThat(service.cardsByIds(List.of())).isEmpty();
    }

    @Test
    void degradedFailureIsUnavailable() {
        when(searcher.search(any())).thenThrow(new OpenSearchUnavailableException("down"));
        when(degraded.search(any(), any(), any(), any(), any()))
                .thenThrow(new BizException(SearchError.SEARCH_UNAVAILABLE));
        assertThatThrownBy(() -> service.search(q("mug", 1L, 1, 24)))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(SearchError.SEARCH_UNAVAILABLE.code()));
    }

    @Test
    void forcedDegradationSkipsTheIndex() {
        when(flags.isOn(SearchService.FORCE_DEGRADED_FLAG)).thenReturn(true);
        when(degraded.search(any(), any(), any(), any(), any()))
                .thenReturn(new SearchResultView(0, 1, 24, List.of(), List.of(), false, null, null, true));
        assertThat(service.search(q("mug", null, 1, 24)).degraded()).isTrue();
        verify(searcher, never()).search(any());
    }

    @Test
    void redirectAnswersWithoutQueryingTheIndex() {
        when(rules.match("deals")).thenReturn(applied("/deals", false, List.of(), List.of(), List.of()));
        SearchResultView v = service.search(q(" DEALS ", null, 1, 24));
        assertThat(v.redirectUrl()).isEqualTo("/deals");
        verify(searcher, never()).search(any());
        verify(stats).recordSearch("deals", false);
    }

    @Test
    void wholeTermBlockReturnsNothingAndIsNotAZeroResultGap() {
        when(rules.match("bad")).thenReturn(applied(null, true, List.of(), List.of(), List.of()));
        SearchResultView v = service.search(q("bad", null, 1, 24));
        assertThat(v.total()).isZero();
        assertThat(v.didYouMean()).isNull();
        verify(searcher, never()).search(any());
        verify(stats).recordSearch("bad", false);
    }

    @Test
    void pinnedProductsLeadPageOneAndShiftLaterPages() {
        when(rules.match("mug")).thenReturn(applied(null, false, List.of(2L, 1L), List.of(70L), List.of()));
        ArgumentCaptor<Criteria> criteria = ArgumentCaptor.forClass(Criteria.class);
        when(searcher.search(criteria.capture())).thenAnswer(i -> {
            Criteria c = i.getArgument(0);
            return c.productIds() != null
                    ? result(2, card(1, 100), card(2, 200))
                    : result(5, card(3, 300), card(4, 400));
        });

        SearchResultView first = service.search(q("mug", null, 1, 4));
        assertThat(first.items()).extracting(ItemCardView::productId).containsExactly(2L, 1L, 3L, 4L);
        assertThat(first.total()).isEqualTo(7);
        Criteria main = criteria.getAllValues().get(1);
        assertThat(main.from()).isZero();
        assertThat(main.size()).isEqualTo(2);
        assertThat(main.excludedFamilyIds()).containsExactlyInAnyOrder(70L, 100L, 200L);
        // 置顶也要满足筛选，隐藏的款不能被置顶带回来
        assertThat(criteria.getAllValues().get(0).excludedFamilyIds()).containsExactly(70L);

        SearchResultView second = service.search(q("mug", null, 2, 4));
        assertThat(second.items()).extracting(ItemCardView::productId).containsExactly(3L, 4L);
        Criteria mainPage2 = criteria.getAllValues().get(3);
        assertThat(mainPage2.from()).isEqualTo(2);
        assertThat(mainPage2.size()).isEqualTo(4);
    }

    @Test
    void pinsAndBoostsOnlyApplyToRelevanceSort() {
        TermRuleSet.Boost boost = new TermRuleSet.Boost("brand_id", "5", new BigDecimal("2"));
        when(rules.match("mug")).thenReturn(applied(null, false, List.of(1L), List.of(), List.of(boost)));
        ArgumentCaptor<Criteria> criteria = ArgumentCaptor.forClass(Criteria.class);
        when(searcher.search(criteria.capture())).thenReturn(result(1, card(3, 300)));
        service.search(
                new SearchQuery("mug", null, null, null, null, null, false, null, null, SortType.PRICE_ASC, 1, 4));
        verify(searcher, times(1)).search(any());
        assertThat(criteria.getValue().boosts()).isEmpty();
        assertThat(criteria.getValue().size()).isEqualTo(4);
    }

    @Test
    void countsOnlyThePlainFirstScreen() {
        when(searcher.search(any())).thenReturn(result(1, card(1, 100)));
        service.search(q("Mug", null, 1, 24));
        verify(stats).recordSearch("mug", false);

        service.search(q("mug", null, 2, 24));
        service.search(q("mug", 1L, 1, 24));
        service.search(q(null, 1L, 1, 24));
        service.search(new SearchQuery("mug", null, List.of(1L), null, null, null, false, null, null, null, 1, 24));
        service.search(new SearchQuery("mug", null, null, null, null, null, true, null, null, null, 1, 24));
        service.search(
                new SearchQuery("mug", null, null, null, null, null, false, null, null, SortType.PRICE_ASC, 1, 24));
        verify(stats, times(1)).recordSearch(anyString(), anyBoolean());
    }

    @Test
    void zeroResultMeansAfterTheRelaxedRetry() {
        when(searcher.search(any())).thenAnswer(i -> {
            Criteria c = i.getArgument(0);
            return c.relaxed() ? result(1, card(1, 100)) : result(0);
        });
        SearchResultView v = service.search(q("rare mug", null, 1, 24));
        assertThat(v.relaxedQuery()).isTrue();
        verify(stats).recordSearch("rare mug", false);

        org.mockito.Mockito.doReturn(result(0)).when(searcher).search(any());
        service.search(q("nothing", null, 1, 24));
        verify(stats).recordSearch("nothing", true);
    }

    @Test
    void homeFloorQueriesSkipRulesAndStats() {
        when(searcher.search(any())).thenReturn(result(1, card(1, 100)));
        assertThat(service.cardsByQuery("mug", null, null, 4)).hasSize(1);
        verify(rules, never()).match(anyString());
        verify(stats, never()).recordSearch(anyString(), anyBoolean());
    }

    @Test
    void delegatesSuggestHotAndClick() {
        when(suggest.hotTerms(5)).thenReturn(List.of("mug"));
        assertThat(service.hotTerms(5)).containsExactly("mug");
        service.suggest("m", 5);
        verify(suggest).suggest("m", 5);
        service.recordClick("mug");
        verify(stats).recordClick("mug");
        service.sitemapFile("index");
        verify(sitemap).file("index");
    }

    @Test
    void similarItemsFiltersByBackendCategoryInStockAndExcludesTheCurrentFamily() {
        ArgumentCaptor<Criteria> criteria = ArgumentCaptor.forClass(Criteria.class);
        when(searcher.search(criteria.capture()))
                .thenReturn(new Result(3, List.of(card(1, 100), card(2, 200), card(3, 300)), List.of(), null));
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

    static ItemCardView card(long productId, long familyId) {
        return new ItemCardView(
                productId,
                familyId,
                "s",
                productId,
                "t",
                null,
                "b",
                null,
                null,
                false,
                1,
                1,
                true,
                false,
                List.of(),
                List.of("PHYSICAL"));
    }

    @Test
    void exposesTheCategoryTree() {
        assertThat(service.categoryTree())
                .singleElement()
                .satisfies(n -> assertThat(n.slug()).isEqualTo("kitchen"));
        assertThat(service.category(1)).isPresent();
    }
}
