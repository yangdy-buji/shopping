package com.yuanyuan.search.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.search.api.TermAction;
import com.yuanyuan.search.domain.TermRuleSet.Rule;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class TermRuleSetTest {

    static final Instant NOW = Instant.parse("2026-11-04T00:00:00Z");

    static Rule rule(
            String q, TermAction a, List<Long> products, List<Long> families, String url, Instant start, Instant end) {
        return new Rule(q, a, products, families, url, null, null, null, start, end);
    }

    @Test
    void noRuleIsNone() {
        assertThat(new TermRuleSet(List.of()).match("mug", NOW).none()).isTrue();
    }

    @Test
    void timeWindowIsRespected() {
        TermRuleSet set = new TermRuleSet(List.of(
                rule("a", TermAction.BLOCK, List.of(), List.of(), null, NOW.plusSeconds(1), null),
                rule("b", TermAction.BLOCK, List.of(), List.of(), null, null, NOW),
                rule("c", TermAction.BLOCK, List.of(), List.of(), null, NOW, NOW.plusSeconds(1))));
        assertThat(set.match("a", NOW).none()).isTrue();
        assertThat(set.match("b", NOW).none()).isTrue();
        assertThat(set.blocked("c", NOW)).isTrue();
    }

    @Test
    void mergesRulesOfTheSameQuery() {
        TermRuleSet set = new TermRuleSet(List.of(
                rule("mug", TermAction.PIN, List.of(1L, 2L), List.of(), null, null, null),
                rule("mug", TermAction.BLOCK, List.of(7L), List.of(70L), null, null, null),
                new Rule(
                        "mug",
                        TermAction.BOOST,
                        List.of(),
                        List.of(),
                        null,
                        "brand_id",
                        "5",
                        new BigDecimal("2"),
                        null,
                        null),
                rule("deals", TermAction.REDIRECT, List.of(), List.of(), "/deals", null, null)));
        TermRuleSet.Applied a = set.match("mug", NOW);
        assertThat(a.pinnedProductIds()).containsExactly(1L, 2L);
        assertThat(a.hiddenFamilyIds()).containsExactly(70L);
        assertThat(a.blocked()).isFalse();
        assertThat(a.boosts())
                .singleElement()
                .satisfies(b -> assertThat(b.field()).isEqualTo("brand_id"));
        assertThat(set.match("deals", NOW).redirectUrl()).isEqualTo("/deals");
    }
}
