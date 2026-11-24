package com.yuanyuan.b2b.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class BlockedTermsTest {

    @Test
    void asciiTermsMatchOnWordBoundaries() {
        assertThat(BlockedTerms.hits(List.of("supplier"), List.of("Suppliers Day")))
                .isEmpty();
        assertThat(BlockedTerms.hits(List.of("supplier"), List.of("our Supplier ships")))
                .containsExactly("supplier");
        assertThat(BlockedTerms.hits(List.of("1688"), List.of("see 1688.com"))).containsExactly("1688");
    }

    @Test
    void chineseTermsMatchByContainment() {
        assertThat(BlockedTerms.hits(List.of("货源"), List.of("稳定货源"))).containsExactly("货源");
    }

    @Test
    void ignoresBlankTermsNullTextsAndDuplicates() {
        assertThat(BlockedTerms.hits(
                        List.of(" ", "taobao", "taobao"), java.util.Arrays.asList(null, "a TAOBAO b", "taobao")))
                .containsExactly("taobao");
        assertThat(BlockedTerms.hits(List.of(), List.of("x"))).isEmpty();
    }

    @Test
    void hyphenatedTermsAreMatchedAsWholeTokens() {
        assertThat(BlockedTerms.hits(List.of("made-in-china"), List.of("Made-In-China list")))
                .containsExactly("made-in-china");
    }
}
