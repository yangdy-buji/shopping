package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.search.api.SearchError;
import com.yuanyuan.search.api.SearchOpsAdminApi.SaveHotTermCommand;
import com.yuanyuan.search.api.SearchOpsAdminApi.SaveSuggestTermCommand;
import com.yuanyuan.search.api.SearchOpsAdminApi.SaveSynonymCommand;
import com.yuanyuan.search.api.SearchOpsAdminApi.SaveTermRuleCommand;
import com.yuanyuan.search.api.TermAction;
import com.yuanyuan.search.application.SearchCatalogSource.ProductForIndex;
import com.yuanyuan.search.infrastructure.HotSearchTermMapper;
import com.yuanyuan.search.infrastructure.HotSearchTermRow;
import com.yuanyuan.search.infrastructure.SearchQueryStatMapper;
import com.yuanyuan.search.infrastructure.SearchSuggestTermMapper;
import com.yuanyuan.search.infrastructure.SearchSynonymMapper;
import com.yuanyuan.search.infrastructure.SearchTermRuleMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 搜索运营保存时的校验（不合法的配置不能进库：同义词会破坏建索引，跳转会变成开放重定向）。 */
class SearchOpsRulesTest {

    final SearchCatalogSource source = mock(SearchCatalogSource.class);
    final HotSearchTermMapper hot = mock(HotSearchTermMapper.class);
    final SearchOpsService service = new SearchOpsService(
            mock(SearchSynonymMapper.class),
            mock(SearchTermRuleMapper.class),
            hot,
            mock(SearchSuggestTermMapper.class),
            mock(SearchQueryStatMapper.class),
            source,
            mock(TermRuleCache.class),
            mock(SuggestService.class),
            null,
            null,
            null,
            null,
            null,
            null,
            Clock.systemUTC());

    static SaveTermRuleCommand rule(
            TermAction action, List<Long> products, String url, String field, String value, String factor) {
        return new SaveTermRuleCommand(
                null,
                null,
                "Mug",
                action,
                products,
                url,
                field,
                value,
                factor == null ? null : new BigDecimal(factor),
                null,
                null,
                "ACTIVE",
                1L);
    }

    static ProductForIndex product(long id, long family) {
        return new ProductForIndex(
                id, family, "ACTIVE", "GOODS", "t", "s", null, null, null, null, List.of(), List.of(), List.of(), null,
                List.of());
    }

    private void invalid(SaveTermRuleCommand c) {
        assertThatThrownBy(() -> service.payload(c))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(SearchError.SEARCH_RULE_INVALID.code()));
    }

    @Test
    void redirectOnlyAllowsSitePaths() {
        invalid(rule(TermAction.REDIRECT, null, "https://evil.com", null, null, null));
        invalid(rule(TermAction.REDIRECT, null, "//evil.com", null, null, null));
        invalid(rule(TermAction.REDIRECT, null, null, null, null, null));
        assertThat(service.payload(rule(TermAction.REDIRECT, null, "/deals", null, null, null)))
                .contains("/deals");
    }

    @Test
    void pinRequiresExistingProducts() {
        invalid(rule(TermAction.PIN, List.of(), null, null, null, null));
        when(source.getProductsForIndex(any())).thenReturn(List.of(product(1, 10)));
        invalid(rule(TermAction.PIN, List.of(1L, 2L), null, null, null, null));
        assertThat(service.payload(rule(TermAction.PIN, List.of(1L), null, null, null, null)))
                .contains("\"1\"");
    }

    @Test
    void pinLimitsProductCount() {
        invalid(rule(
                TermAction.PIN,
                java.util.stream.LongStream.rangeClosed(1, 21).boxed().toList(),
                null,
                null,
                null,
                null));
    }

    @Test
    void blockResolvesProductsToFamiliesOrBlocksTheWholeTerm() {
        when(source.getProductsForIndex(any())).thenReturn(List.of(product(1, 10), product(2, 10)));
        assertThat(service.payload(rule(TermAction.BLOCK, List.of(1L, 2L), null, null, null, null)))
                .contains("\"familyIds\":[\"10\"]");
        assertThat(service.payload(rule(TermAction.BLOCK, null, null, null, null, null)))
                .isEqualTo("{}");
    }

    @Test
    void boostAndBuryValidateFieldAndFactor() {
        invalid(rule(TermAction.BOOST, null, null, "title", "x", "2"));
        invalid(rule(TermAction.BOOST, null, null, "brand_id", "5", "0.5"));
        invalid(rule(TermAction.BOOST, null, null, "brand_id", "5", "11"));
        invalid(rule(TermAction.BURY, null, null, "brand_id", "5", "2"));
        invalid(rule(TermAction.BURY, null, null, "brand_id", " ", "0.5"));
        assertThat(service.payload(rule(TermAction.BOOST, null, null, "brand_id", "5", "2.5")))
                .contains("\"factor\":\"2.5\"");
        assertThat(service.payload(rule(TermAction.BURY, null, null, "tags", "x", "0.5")))
                .contains("\"field\":\"tags\"");
    }

    @Test
    void windowMustBeOrdered() {
        Instant t = Instant.parse("2026-11-04T00:00:00Z");
        assertThatThrownBy(() -> service.saveTermRule(new SaveTermRuleCommand(
                        null, null, "mug", TermAction.BLOCK, null, null, null, null, null, t, t, "ACTIVE", 1L)))
                .isInstanceOf(BizException.class);
    }

    @Test
    void synonymSyntaxIsRejected() {
        assertThatThrownBy(() -> service.saveSynonym(new SaveSynonymCommand(null, null, "a => b, c", "ACTIVE", 1L)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(SearchError.SEARCH_SYNONYM_INVALID.code()));
    }

    @Test
    void termsLookingLikePersonalDataAreRejected() {
        assertThatThrownBy(() -> service.saveHotTerm(
                        new SaveHotTermCommand(null, null, "jane@example.com", 1, null, null, "ACTIVE", 1L)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.saveSuggestTerm(
                        new SaveSuggestTermCommand(null, null, "mug", "NOPE", null, 1, "ACTIVE", 1L)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.saveSuggestTerm(
                        new SaveSuggestTermCommand(null, null, "mug", "ADD", null, 0, "ACTIVE", 1L)))
                .isInstanceOf(BizException.class);
    }

    @Test
    void reportRangeIsLimited() {
        LocalDate from = LocalDate.parse("2026-01-01");
        PageQuery page = new PageQuery(1, 20);
        assertThatThrownBy(() -> service.queryReport(from, from.minusDays(1), true, page))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.queryReport(from, from.plusDays(93), true, page))
                .isInstanceOf(BizException.class);
        assertThat(service.queryReport(from, from.plusDays(92), true, page).items())
                .isEmpty();
    }

    @Test
    void staleVersionConflicts() {
        HotSearchTermRow row = new HotSearchTermRow();
        row.id = 1L;
        row.source = "STAT";
        when(hot.selectById(1L)).thenReturn(row);
        when(hot.update(any(), any())).thenReturn(0);
        assertThatThrownBy(
                        () -> service.saveHotTerm(new SaveHotTermCommand(1L, 3, "mug", 1, null, null, "OFFLINE", 1L)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(SearchError.SEARCH_OPS_CONFLICT.code()));
    }
}
