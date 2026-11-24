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

    @Test
    void digitsAdjacentToAsciiTermBlockTheMatch() {
        assertThat(BlockedTerms.hits(List.of("1688"), List.of("item 16889", "x21688")))
                .isEmpty();
        assertThat(BlockedTerms.hits(List.of("supplier"), List.of("supplier2"))).isEmpty();
    }

    @Test
    void hyphenAndApostropheAreBoundaries() {
        assertThat(BlockedTerms.hits(List.of("supplier"), List.of("the supplier's list")))
                .containsExactly("supplier");
        assertThat(BlockedTerms.hits(List.of("supplier"), List.of("sub-supplier")))
                .containsExactly("supplier");
    }

    @Test
    void whitespaceRunsAreNormalizedInTermsAndTexts() {
        assertThat(BlockedTerms.hits(List.of("factory price"), List.of("Factory\u00A0\u00A0price", "x")))
                .containsExactly("factory price");
        assertThat(BlockedTerms.hits(List.of("factory price"), List.of("factory\n\tprice")))
                .containsExactly("factory price");
        assertThat(BlockedTerms.hits(List.of("factory  price"), List.of("factory price")))
                .containsExactly("factory  price");
    }
}
