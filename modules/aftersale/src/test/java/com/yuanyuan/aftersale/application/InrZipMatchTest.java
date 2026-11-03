package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** INR 签收邮编与收货邮编前 3 位比对（iteration-4 #339）：都有值且不同才算误投；缺失不否定签收证明。 */
class InrZipMatchTest {

    @Test
    void mismatchOnlyWhenBothZip3KnownAndDifferent() {
        assertThat(BuyerAftersaleService.zipMismatch("94105-1234", "941")).isFalse();
        assertThat(BuyerAftersaleService.zipMismatch("10001", "941")).isTrue();
        assertThat(BuyerAftersaleService.zipMismatch(null, "941")).isFalse();
        assertThat(BuyerAftersaleService.zipMismatch("94105", null)).isFalse();
        assertThat(BuyerAftersaleService.zipMismatch("94", "941")).isFalse();
    }
}
