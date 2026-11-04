package com.yuanyuan.search.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SynonymTermsTest {

    @Test
    void canonicalizesAndDeduplicates() {
        assertThat(SynonymTerms.canonical(" Tumbler ,travel   MUG, tumbler")).contains("tumbler, travel mug");
        assertThat(SynonymTerms.canonical("t-shirt, tee")).contains("t-shirt, tee");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "mug", "mug, mug", "a => b, c", "a, b # comment", "a,\nb", "a,,b", ",a,b", "=>, b"})
    void rejectsSyntaxAndSingleTerms(String raw) {
        assertThat(SynonymTerms.canonical(raw)).isEmpty();
    }

    @Test
    void rejectsTooLong() {
        assertThat(SynonymTerms.canonical("a".repeat(65) + ", b")).isEmpty();
        assertThat(SynonymTerms.canonical(null)).isEmpty();
    }
}
