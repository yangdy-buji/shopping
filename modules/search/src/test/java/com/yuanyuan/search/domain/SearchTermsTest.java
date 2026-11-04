package com.yuanyuan.search.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SearchTermsTest {

    @Test
    void normalizesCaseWhitespaceAndLength() {
        assertThat(SearchTerms.normalize("  Travel \t  MUG ")).isEqualTo("travel mug");
        assertThat(SearchTerms.normalize(null)).isEmpty();
        assertThat(SearchTerms.normalize("   ")).isEmpty();
        assertThat(SearchTerms.normalize("a".repeat(200))).hasSize(128);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "jane.doe@example.com",
                "contact jane@example.com please",
                "4242 4242 4242 4242",
                "4242424242424242",
                "(415) 555-0123",
                "415-555-0123",
                "4155550123",
                "14155550123",
                "123-45-6789",
                "123 main st",
                "500 w oak avenue apt 4",
                "po-20261104123456",
            })
    void sensitiveShapesAreNotRecorded(String q) {
        assertThat(SearchTerms.looksSensitive(SearchTerms.normalize(q))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "travel mug",
                "12 oz tumbler",
                "iphone 15 case",
                "012345678905",
                "ipad 10.9 inch",
                "3 piece bed set",
                "40 ounce stanley",
                "street lights 2 pack"
            })
    void ordinaryProductQueriesAreRecorded(String q) {
        assertThat(SearchTerms.looksSensitive(SearchTerms.normalize(q))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/c/mugs-1", "/deals", "/p/mug-2?v=3"})
    void sitePathsAreAllowed(String url) {
        assertThat(SearchTerms.isSitePath(url)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"//evil.com", "https://evil.com", "/\\evil.com", "javascript:alert(1)", "/a b", "relative"})
    void openRedirectsAreRejected(String url) {
        assertThat(SearchTerms.isSitePath(url)).isFalse();
    }
}
