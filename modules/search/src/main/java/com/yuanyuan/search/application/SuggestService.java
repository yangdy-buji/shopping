package com.yuanyuan.search.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.search.api.SearchApi.SuggestItem;
import com.yuanyuan.search.domain.SearchTerms;
import com.yuanyuan.search.infrastructure.HotSearchTermMapper;
import com.yuanyuan.search.infrastructure.HotSearchTermRow;
import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import com.yuanyuan.search.infrastructure.SuggestStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 联想词与热搜（搜索与导购 G4）。联想失败或降级时返回空列表，搜索框不受影响；疑似个人信息的前缀不发往索引。
 * 整词屏蔽与“隐藏”的词不出现在联想和热搜里。
 */
@Component
public class SuggestService {

    private static final Logger log = LoggerFactory.getLogger(SuggestService.class);
    static final int MAX_LIMIT = 10;
    static final int MAX_HOT = 20;
    private static final Duration HOT_TTL = Duration.ofSeconds(60);

    private final SuggestStore store;
    private final TermRuleCache rules;
    private final HotSearchTermMapper hot;
    private final FeatureFlags flags;
    private final Clock clock;

    private record HotSnapshot(List<String> terms, Instant loadedAt) {}

    private volatile HotSnapshot hotSnapshot;

    SuggestService(SuggestStore store, TermRuleCache rules, HotSearchTermMapper hot, FeatureFlags flags, Clock clock) {
        this.store = store;
        this.rules = rules;
        this.hot = hot;
        this.flags = flags;
        this.clock = clock;
    }

    List<SuggestItem> suggest(String prefix, int limit) {
        String normalized = SearchTerms.normalize(prefix);
        int n = Math.max(1, Math.min(limit, MAX_LIMIT));
        if (normalized.isEmpty()
                || SearchTerms.looksSensitive(normalized)
                || flags.isOn(SearchService.FORCE_DEGRADED_FLAG)) {
            return List.of();
        }
        List<SuggestStore.Hit> hits;
        try {
            // 多取一些：去重与屏蔽词过滤后仍能填满
            hits = store.suggest(normalized, n * 2);
        } catch (OpenSearchUnavailableException e) {
            log.debug("suggest unavailable: {}", e.getMessage());
            return List.of();
        }
        Set<String> seen = new HashSet<>();
        List<SuggestItem> out = new ArrayList<>();
        for (SuggestStore.Hit h : hits) {
            String key = SearchTerms.normalize(h.text());
            if (!key.isEmpty() && !rules.hiddenFromSuggest(key) && seen.add(key)) {
                out.add(new SuggestItem(h.text(), h.categoryId(), h.categoryName()));
                if (out.size() == n) {
                    break;
                }
            }
        }
        return out;
    }

    List<String> hotTerms(int limit) {
        int n = Math.max(1, Math.min(limit, MAX_HOT));
        return activeHot().stream()
                .filter(t -> !rules.hiddenFromSuggest(SearchTerms.normalize(t)))
                .limit(n)
                .toList();
    }

    void invalidateHot() {
        hotSnapshot = null;
    }

    private List<String> activeHot() {
        Instant now = clock.instant();
        HotSnapshot s = hotSnapshot;
        if (s != null && s.loadedAt().plus(HOT_TTL).isAfter(now)) {
            return s.terms();
        }
        try {
            LocalDateTime t = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
            List<String> terms = hot
                    .selectList(new QueryWrapper<HotSearchTermRow>()
                            .eq("status", "ACTIVE")
                            .and(w -> w.isNull("start_at").or().le("start_at", t))
                            .and(w -> w.isNull("end_at").or().gt("end_at", t))
                            .orderByAsc("sort")
                            .orderByAsc("id")
                            .last("LIMIT " + MAX_HOT * 2))
                    .stream()
                    .map(r -> r.term)
                    .toList();
            hotSnapshot = new HotSnapshot(terms, now);
            return terms;
        } catch (RuntimeException e) {
            log.warn("hot search terms unavailable: {}", e.toString());
            return s == null ? List.of() : s.terms();
        }
    }
}
