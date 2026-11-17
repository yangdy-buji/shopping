package com.yuanyuan.spi.tck;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 与运行时 ContractVersions 同口径的范围写法。 */
class VersionRangesTest {

    @Test
    void mavenStyleRanges() {
        assertThat(VersionRanges.inRange("1.2", "[1.0,2.0)")).isTrue();
        assertThat(VersionRanges.inRange("2.0", "[1.0,2.0)")).isFalse();
        assertThat(VersionRanges.inRange("2.0", "[1.0,2.0]")).isTrue();
        assertThat(VersionRanges.inRange("1.0", "(1.0,2.0)")).isFalse();
        assertThat(VersionRanges.inRange("9.0", "[1.0,)")).isTrue();
        assertThat(VersionRanges.inRange("1.0", "[1.0]")).isTrue();
        assertThat(VersionRanges.inRange("1.1", "[1.0]")).isFalse();
        assertThat(VersionRanges.inRange("1.1", "1.0")).isTrue();
        assertThat(VersionRanges.inRange("0.9", "1.0")).isFalse();
    }

    @Test
    void validation() {
        assertThat(VersionRanges.isValidRange("[1.0,2.0)")).isTrue();
        assertThat(VersionRanges.isValidRange("(,2.0)")).isTrue();
        assertThat(VersionRanges.isValidRange("1.0")).isTrue();
        assertThat(VersionRanges.isValidRange("[2.0,1.0)")).isFalse();
        assertThat(VersionRanges.isValidRange("[,]")).isFalse();
        assertThat(VersionRanges.isValidRange("(1.0)")).isFalse();
        assertThat(VersionRanges.isValidRange("[1.x,2.0)")).isFalse();
        assertThat(VersionRanges.isValidRange("")).isFalse();
        assertThat(VersionRanges.parse("shop-spi-payment:[1.0,2.0)"))
                .hasValueSatisfying(r -> assertThat(r.capability()).isEqualTo("payment"));
        assertThat(VersionRanges.parse("shop-spi-test-echo : [1.0,2.0)"))
                .hasValueSatisfying(r -> assertThat(r.toString()).isEqualTo("shop-spi-test-echo:[1.0,2.0)"));
        assertThat(VersionRanges.parse("payment:[1.0,2.0)")).isEmpty();
        assertThat(VersionRanges.parse("shop-spi-payment")).isEmpty();
        assertThat(VersionRanges.parse(null)).isEmpty();
    }
}
