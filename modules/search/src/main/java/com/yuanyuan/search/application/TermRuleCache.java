package com.yuanyuan.search.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.search.api.TermAction;
import com.yuanyuan.search.domain.SearchTerms;
import com.yuanyuan.search.domain.TermRuleSet;
import com.yuanyuan.search.domain.TermRuleSet.Rule;
import com.yuanyuan.search.infrastructure.SearchSuggestTermMapper;
import com.yuanyuan.search.infrastructure.SearchSuggestTermRow;
import com.yuanyuan.search.infrastructure.SearchTermRuleMapper;
import com.yuanyuan.search.infrastructure.SearchTermRuleRow;
import java.math.BigDecimal;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 干预规则与隐藏联想词的本实例快照（60 秒，保存时失效本实例，与首页楼层一致）。搜索路径不查库；
 * 读库失败沿用上一份快照，没有快照时视为没有规则，不影响搜索本身。
 */
@Component
public class TermRuleCache {

    private static final Logger log = LoggerFactory.getLogger(TermRuleCache.class);
    static final Duration TTL = Duration.ofSeconds(60);
    static final String ACTIVE = "ACTIVE";
    static final String HIDE = "HIDE";

    private final SearchTermRuleMapper rules;
    private final SearchSuggestTermMapper suggestTerms;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    private record Snapshot(TermRuleSet rules, Set<String> hiddenSuggest, Instant loadedAt) {}

    private volatile Snapshot snapshot;

    TermRuleCache(SearchTermRuleMapper rules, SearchSuggestTermMapper suggestTerms, Clock clock) {
        this.rules = rules;
        this.suggestTerms = suggestTerms;
        this.clock = clock;
    }

    TermRuleSet.Applied match(String normalized) {
        if (normalized.isEmpty()) {
            return TermRuleSet.Applied.NONE;
        }
        return current().rules().match(normalized, clock.instant());
    }

    /** 联想与热搜要剔除的词：整词屏蔽或联想词干预为隐藏。 */
    boolean hiddenFromSuggest(String normalized) {
        Snapshot s = current();
        return s.hiddenSuggest().contains(normalized) || s.rules().blocked(normalized, clock.instant());
    }

    boolean blocked(String normalized) {
        return current().rules().blocked(normalized, clock.instant());
    }

    void invalidate() {
        snapshot = null;
    }

    private Snapshot current() {
        Instant now = clock.instant();
        Snapshot s = snapshot;
        if (s != null && s.loadedAt().plus(TTL).isAfter(now)) {
            return s;
        }
        try {
            Snapshot loaded = new Snapshot(new TermRuleSet(loadRules()), loadHidden(), now);
            snapshot = loaded;
            return loaded;
        } catch (RuntimeException e) {
            log.warn("search term rules unavailable, using last snapshot: {}", e.toString());
            Snapshot fallback = new Snapshot(
                    s == null ? TermRuleSet.EMPTY : s.rules(), s == null ? Set.of() : s.hiddenSuggest(), now);
            snapshot = fallback;
            return fallback;
        }
    }

    private List<Rule> loadRules() {
        List<Rule> out = new ArrayList<>();
        for (SearchTermRuleRow row : rules.selectList(new QueryWrapper<SearchTermRuleRow>().eq("status", ACTIVE))) {
            try {
                out.add(toRule(row));
            } catch (RuntimeException e) {
                // 坏的一条（只可能来自手工改库）不能让全部规则失效
                log.warn("skip invalid search term rule {}: {}", row.id, e.toString());
            }
        }
        return out;
    }

    private Set<String> loadHidden() {
        Set<String> out = new HashSet<>();
        for (SearchSuggestTermRow row : suggestTerms.selectList(
                new QueryWrapper<SearchSuggestTermRow>().eq("status", ACTIVE).eq("action", HIDE))) {
            out.add(SearchTerms.normalize(row.term));
        }
        return out;
    }

    Rule toRule(SearchTermRuleRow row) {
        JsonNode p = json.readTree(row.payload == null ? "{}" : row.payload);
        return new Rule(
                row.query,
                TermAction.valueOf(row.action),
                longs(p.path("productIds")),
                longs(p.path("familyIds")),
                p.path("url").asString(null),
                p.path("field").asString(null),
                p.path("value").asString(null),
                p.path("factor").isMissingNode()
                        ? null
                        : new BigDecimal(p.path("factor").asString()),
                instant(row.startAt),
                instant(row.endAt));
    }

    private static List<Long> longs(JsonNode arr) {
        List<Long> out = new ArrayList<>();
        arr.forEach(n -> out.add(Long.valueOf(n.asString())));
        return out;
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
