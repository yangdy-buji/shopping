package com.yuanyuan.b2b.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SlugRulesTest {

    @Test
    void acceptsLowercaseWordsWithSingleHyphens() {
        assertThat(SlugRules.isValid("enamel-pin-set")).isTrue();
        assertThat(SlugRules.isValid("a1")).isTrue();
    }

    @Test
    void rejectsOtherShapes() {
        assertThat(SlugRules.isValid("Enamel_pin")).isFalse();
        assertThat(SlugRules.isValid("-a")).isFalse();
        assertThat(SlugRules.isValid("a--b")).isFalse();
        assertThat(SlugRules.isValid("a-")).isFalse();
        assertThat(SlugRules.isValid("")).isFalse();
        assertThat(SlugRules.isValid(null)).isFalse();
    }

    @Test
    void limitsLengthTo96() {
        assertThat(SlugRules.isValid("a".repeat(96))).isTrue();
        assertThat(SlugRules.isValid("a".repeat(97))).isFalse();
    }

    @Test
    void columnWidthOverload() {
        assertThat(SlugRules.isValid("a".repeat(64), 64)).isTrue();
        assertThat(SlugRules.isValid("a".repeat(65), 64)).isFalse();
    }
}
