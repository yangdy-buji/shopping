package com.yuanyuan.supply.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 哪些售后要向供应商索赔（平台 SPI S6、S11）。 */
class AftersaleClaimListenerTest {

    @Test
    void sellerFaultReasonsAndReturnToSenderAreClaimable() {
        assertThat(AftersaleClaimListener.claimable("SELLER", "DAMAGED_IN_SHIPPING"))
                .isTrue();
        assertThat(AftersaleClaimListener.claimable("SELLER", "NOT_AS_DESCRIBED"))
                .isFalse();
        assertThat(AftersaleClaimListener.claimable("BUYER", "DAMAGED_IN_SHIPPING"))
                .isFalse();
        assertThat(AftersaleClaimListener.claimable("SELLER", null)).isFalse();
        // 退回发件人：货在供应商处，不论责任方
        assertThat(AftersaleClaimListener.claimable("BUYER", "RETURN_TO_SENDER"))
                .isTrue();
    }
}
