package com.yuanyuan.search.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.search.infrastructure.HotSearchTermMapper;
import com.yuanyuan.search.infrastructure.HotSearchTermRow;
import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import com.yuanyuan.search.infrastructure.SuggestStore;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;

class SuggestServiceTest {

    final SuggestStore store = mock(SuggestStore.class);
    final TermRuleCache rules = mock(TermRuleCache.class);
    final HotSearchTermMapper hot = mock(HotSearchTermMapper.class);
    final FeatureFlags flags = mock(FeatureFlags.class);
    final SuggestService service = new SuggestService(store, rules, hot, flags, Clock.systemUTC());

    @Test
    void dedupesFiltersHiddenAndLimits() {
        when(store.suggest("mu", 4))
                .thenReturn(List.of(
                        new SuggestStore.Hit("Mugs", 7L, "Mugs"),
                        new SuggestStore.Hit("mugs", null, null),
                        new SuggestStore.Hit("Mug Bad", null, null),
                        new SuggestStore.Hit("Mug 20oz", null, null),
                        new SuggestStore.Hit("Mug Set", null, null)));
        when(rules.hiddenFromSuggest("mug bad")).thenReturn(true);
        var out = service.suggest(" MU ", 2);
        assertThat(out).extracting(i -> i.text()).containsExactly("Mugs", "Mug 20oz");
        assertThat(out.getFirst().targetCategoryId()).isEqualTo(7L);
    }

    @Test
    void outageReturnsEmptyInsteadOfFailing() {
        when(store.suggest(anyString(), anyInt())).thenThrow(new OpenSearchUnavailableException("down"));
        assertThat(service.suggest("mu", 5)).isEmpty();
    }

    @Test
    void forcedDegradationAndSensitivePrefixSkipTheIndex() {
        assertThat(service.suggest("jane@example.com", 5)).isEmpty();
        assertThat(service.suggest("  ", 5)).isEmpty();
        when(flags.isOn(SearchService.FORCE_DEGRADED_FLAG)).thenReturn(true);
        assertThat(service.suggest("mu", 5)).isEmpty();
        verify(store, never()).suggest(anyString(), anyInt());
    }

    @Test
    void hotTermsFilterBlockedAndCache() {
        HotSearchTermRow a = new HotSearchTermRow();
        a.term = "mug";
        HotSearchTermRow b = new HotSearchTermRow();
        b.term = "bad";
        when(hot.selectList(any())).thenReturn(List.of(a, b));
        when(rules.hiddenFromSuggest("bad")).thenReturn(true);
        assertThat(service.hotTerms(5)).containsExactly("mug");
        service.hotTerms(5);
        verify(hot, org.mockito.Mockito.times(1)).selectList(any());
        service.invalidateHot();
        service.hotTerms(5);
        verify(hot, org.mockito.Mockito.times(2)).selectList(any());
    }
}
