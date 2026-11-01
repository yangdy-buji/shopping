package com.yuanyuan.config.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.config.FlagContext;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class FlagRuleTest {

    @Test
    void noRulesMeansOnEverywhere() {
        assertThat(FlagRule.ALL.matches("k", "prod", FlagContext.empty())).isTrue();
    }

    @Test
    void envGate() {
        FlagRule rule = new FlagRule(Set.of("dev", "staging"), null, null, null);
        assertThat(rule.matches("k", "dev", FlagContext.empty())).isTrue();
        assertThat(rule.matches("k", "prod", FlagContext.empty())).isFalse();
    }

    @Test
    void whitelistAndEnvCombine() {
        FlagRule rule = new FlagRule(Set.of("prod"), Set.of(7L), Set.of(1L), null);
        assertThat(rule.matches("k", "prod", FlagContext.ofUser(7))).isTrue();
        assertThat(rule.matches("k", "prod", FlagContext.ofSeller(1))).isTrue();
        assertThat(rule.matches("k", "prod", FlagContext.ofUser(8))).isFalse();
        assertThat(rule.matches("k", "dev", FlagContext.ofUser(7))).isFalse();
        assertThat(rule.matches("k", "prod", FlagContext.empty())).isFalse();
    }

    @Test
    void percentageIsStableAndRoughlyProportional() {
        FlagRule rule = new FlagRule(null, null, null, 10);
        long on = LongStream.range(0, 10_000)
                .filter(u -> rule.matches("checkout.new", "prod", FlagContext.ofUser(u)))
                .count();
        assertThat(on).isBetween(800L, 1200L);
        boolean first = rule.matches("checkout.new", "prod", FlagContext.ofUser(42));
        for (int i = 0; i < 5; i++) {
            assertThat(rule.matches("checkout.new", "prod", FlagContext.ofUser(42)))
                    .isEqualTo(first);
        }
        assertThat(new FlagRule(null, null, null, 0).matches("k", "prod", FlagContext.ofUser(1)))
                .isFalse();
        assertThat(new FlagRule(null, null, null, 100).matches("k", "prod", FlagContext.empty()))
                .isTrue();
        assertThat(new FlagRule(null, null, null, 50).matches("k", "prod", FlagContext.empty()))
                .isFalse();
    }

    @Test
    void validatesPercentage() {
        assertThatThrownBy(() -> new FlagRule(null, null, null, 101)).isInstanceOf(IllegalArgumentException.class);
    }
}
