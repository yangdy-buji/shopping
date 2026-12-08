package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.promotion.api.PromotionQueryApi;
import com.yuanyuan.promotion.api.PromotionQueryApi.QualifyingScopeView;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.search.api.SearchApi.PromotionInfo;
import com.yuanyuan.search.api.SearchApi.SearchQuery;
import com.yuanyuan.search.api.SearchApi.SearchResultView;
import com.yuanyuan.search.domain.PromotionScopeFilter;
import com.yuanyuan.search.domain.TermRuleSet;
import com.yuanyuan.search.infrastructure.ItemSearcher;
import com.yuanyuan.search.infrastructure.ItemSearcher.Criteria;
import com.yuanyuan.search.infrastructure.ItemSearcher.Result;
import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 买家搜索按活动筛选（“Shop qualifying items”，变更 iteration-5 #760）。 */
class SearchPromotionFilterTest {

    final ItemSearcher searcher = mock(ItemSearcher.class);
    final TermRuleCache rules = mock(TermRuleCache.class);
    final QueryStatRecorder stats = mock(QueryStatRecorder.class);
    final DegradedSearch degraded = mock(DegradedSearch.class);
    final FeatureFlags flags = mock(FeatureFlags.class);
    final PromotionQueryApi promotions = mock(PromotionQueryApi.class);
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
            return List.of();
        }
    };
    final SearchService service = new SearchService(
            searcher,
            new CategoryCache(source, Clock.systemUTC()),
            rules,
            stats,
            degraded,
            mock(SuggestService.class),
            mock(SitemapService.class),
            flags,
            SearchMetrics.noop(),
            null,
            promotions);

    SearchPromotionFilterTest() {
        when(rules.match(anyString())).thenReturn(TermRuleSet.Applied.NONE);
    }

    static SearchQuery q(String keyword, Long promotionId) {
        return new SearchQuery(keyword, null, null, null, null, null, false, null, null, null, 1, 24)
                .withPromotion(promotionId);
    }

    static ScopeRule scope(Set<Long> categories, Set<Long> offers, Set<Long> excludeProducts) {
        return new ScopeRule(
                Set.of("PHYSICAL"), categories, null, null, offers, excludeProducts, null, null, null, false, true);
    }

    static QualifyingScopeView view(ScopeRule scope, Set<Long> offerProducts) {
        return new QualifyingScopeView(
                42L, 1L, PromotionType.ORDER_THRESHOLD, "Save $10 on $150+", false, scope, offerProducts, Set.of());
    }

    @Test
    void inactiveOrUnknownPromotionIsEmptyWithoutQueryingTheIndex() {
        when(promotions.qualifyingScope(9L)).thenReturn(Optional.empty());

        SearchResultView v = service.search(q(null, 9L));

        assertThat(v.total()).isZero();
        assertThat(v.items()).isEmpty();
        // 没有活动说明：买家端据此显示“活动已结束”，而不是不过滤地列出全店商品
        assertThat(v.promotion()).isNull();
        verify(searcher, never()).search(any());
        verify(degraded, never()).search(any(), any(), any(), any(), any());
    }

    @Test
    void activePromotionFiltersEveryQueryAndCarriesTheLabel() {
        when(promotions.qualifyingScope(42L))
                .thenReturn(Optional.of(view(scope(Set.of(10L), Set.of(501L), Set.of(31L)), Set.of(301L))));
        when(rules.match("mug")).thenReturn(new TermRuleSet.Applied(null, false, List.of(5L), List.of(), List.of()));
        ArgumentCaptor<Criteria> criteria = ArgumentCaptor.forClass(Criteria.class);
        when(searcher.search(criteria.capture())).thenReturn(new Result(0, List.of(), List.of(), null));

        SearchResultView v = service.search(q("mug", 42L));

        assertThat(v.promotion()).isEqualTo(new PromotionInfo(42L, "Save $10 on $150+"));
        // 置顶、主查询、零结果减词重试都带活动筛选：置顶商品不能绕过活动范围
        assertThat(criteria.getAllValues()).hasSize(3).allSatisfy(c -> {
            PromotionScopeFilter p = c.promotion();
            assertThat(p).isNotNull();
            assertThat(p.sellerId()).isEqualTo(1L);
            assertThat(p.restricted()).isTrue();
            assertThat(p.categoryIds()).containsExactly(10L);
            assertThat(p.productIds()).containsExactly(301L);
            assertThat(p.excludeProductIds()).containsExactly(31L);
            assertThat(p.fulfillmentTypes()).containsExactly("PHYSICAL");
        });
        assertThat(criteria.getAllValues().get(2).relaxed()).isTrue();
        // 按活动筛选不是买家自发的查询，不进查询统计
        verify(stats, never()).recordSearch(anyString(), anyBoolean());
    }

    @Test
    void degradedSearchGetsTheSameFilter() {
        when(promotions.qualifyingScope(42L)).thenReturn(Optional.of(view(scope(null, null, null), Set.of())));
        when(searcher.search(any())).thenThrow(new OpenSearchUnavailableException("down"));
        ArgumentCaptor<PromotionScopeFilter> filter = ArgumentCaptor.forClass(PromotionScopeFilter.class);
        when(degraded.search(any(), any(), any(), any(), filter.capture()))
                .thenReturn(new SearchResultView(0, 1, 24, List.of(), List.of(), false, null, null, true));

        SearchResultView v = service.search(q(null, 42L));

        assertThat(v.degraded()).isTrue();
        assertThat(v.promotion()).isEqualTo(new PromotionInfo(42L, "Save $10 on $150+"));
        // 只限履约类型、不圈品：该卖家全店
        assertThat(filter.getValue().restricted()).isFalse();
    }

    @Test
    void noPromotionLeavesCriteriaUntouched() {
        ArgumentCaptor<Criteria> criteria = ArgumentCaptor.forClass(Criteria.class);
        when(searcher.search(criteria.capture())).thenReturn(new Result(0, List.of(), List.of(), null));

        SearchResultView v = service.search(q("mug", null));

        assertThat(v.promotion()).isNull();
        assertThat(criteria.getAllValues())
                .allSatisfy(c -> assertThat(c.promotion()).isNull());
        verify(promotions, never()).qualifyingScope(eq(42L));
    }

    @Test
    void offerOnlyScopeWhoseOffersAreGoneMatchesNothingRatherThanTheWholeStore() {
        PromotionScopeFilter f = SearchService.scopeFilter(view(scope(null, Set.of(501L), null), Set.of()));

        assertThat(f.restricted()).isTrue();
        assertThat(f.productIds()).isEmpty();
    }

    @Test
    void sitewideScopeIsUnrestricted() {
        PromotionScopeFilter f = SearchService.scopeFilter(new QualifyingScopeView(
                7L, 1L, PromotionType.FREE_SHIPPING, "Free shipping on $35+", true, null, null, null));

        assertThat(f.restricted()).isFalse();
        assertThat(f.fulfillmentTypes()).isEmpty();
        assertThat(f.label()).isEqualTo("Free shipping on $35+");
    }

    // ------------------------------------------------------------ 按券筛选（cn-#56）

    @Test
    void couponFilterUsesTheTemplateScopeAndCarriesTheCouponName() {
        when(promotions.couponQualifyingScope(77L))
                .thenReturn(Optional.of(new QualifyingScopeView(
                        77L, 1L, null, "新人券", true, scope(Set.of(10L), null, Set.of(31L)), Set.of(), Set.of())));
        ArgumentCaptor<Criteria> criteria = ArgumentCaptor.forClass(Criteria.class);
        when(searcher.search(criteria.capture())).thenReturn(new Result(0, List.of(), List.of(), null));

        SearchResultView v = service.search(q(null, null).withCoupon(77L));

        assertThat(v.promotion()).isEqualTo(new PromotionInfo(77L, "新人券"));
        assertThat(criteria.getAllValues()).isNotEmpty().allSatisfy(c -> {
            assertThat(c.promotion().restricted()).isTrue();
            assertThat(c.promotion().categoryIds()).containsExactly(10L);
            assertThat(c.promotion().excludeProductIds()).containsExactly(31L);
        });
        verify(promotions, never()).qualifyingScope(anyLong());
        verify(stats, never()).recordSearch(anyString(), anyBoolean());
    }

    @Test
    void draftOrUnknownCouponTemplateIsEmptyWithoutQueryingTheIndex() {
        when(promotions.couponQualifyingScope(8L)).thenReturn(Optional.empty());

        SearchResultView v = service.search(q(null, null).withCoupon(8L));

        assertThat(v.total()).isZero();
        assertThat(v.promotion()).isNull();
        verify(searcher, never()).search(any());
    }

    @Test
    void couponAndPromotionTogetherAreRejected() {
        assertThatThrownBy(() -> service.search(q(null, 42L).withCoupon(77L)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.errorCode()).isEqualTo(CommonError.COMMON_INVALID_ARGUMENT));
        verify(searcher, never()).search(any());
    }
}
