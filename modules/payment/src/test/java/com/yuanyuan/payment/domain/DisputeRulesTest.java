package com.yuanyuan.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 渠道拒付状态映射（变更 iteration-4 #41）。 */
class DisputeRulesTest {

    @Test
    void inquiryStatuses() {
        assertThat(DisputeRules.isInquiry("warning_needs_response")).isTrue();
        assertThat(DisputeRules.isInquiry("warning_under_review")).isTrue();
        assertThat(DisputeRules.isInquiry("warning_closed")).isTrue();
        assertThat(DisputeRules.isInquiry("charge_refunded")).isTrue();
        assertThat(DisputeRules.isInquiry("needs_response")).isFalse();
        assertThat(DisputeRules.isInquiry(null)).isFalse();
    }

    @Test
    void targets() {
        assertThat(DisputeRules.target("needs_response", false)).isEqualTo("OPEN");
        assertThat(DisputeRules.target("warning_needs_response", false)).isEqualTo("OPEN");
        assertThat(DisputeRules.target("under_review", false)).isEqualTo("UNDER_REVIEW");
        assertThat(DisputeRules.target("won", false)).isEqualTo("WON");
        assertThat(DisputeRules.target("lost", false)).isEqualTo("LOST");
        assertThat(DisputeRules.target("lost", true)).isEqualTo("ACCEPTED");
        assertThat(DisputeRules.target("warning_closed", false)).isEqualTo("INQUIRY_CLOSED");
        assertThat(DisputeRules.target("something_new", false)).isNull();
        assertThat(DisputeRules.target(null, false)).isNull();
        assertThat(DisputeRules.openStatus("under_review")).isEqualTo("UNDER_REVIEW");
        assertThat(DisputeRules.openStatus("warning_under_review")).isEqualTo("UNDER_REVIEW");
        assertThat(DisputeRules.openStatus("needs_response")).isEqualTo("OPEN");
    }

    @Test
    void finalAndLoss() {
        assertThat(DisputeRules.isFinal("WON")).isTrue();
        assertThat(DisputeRules.isFinal("INQUIRY_CLOSED")).isTrue();
        assertThat(DisputeRules.isFinal("OPEN")).isFalse();
        assertThat(DisputeRules.isFinal(null)).isFalse();
        assertThat(DisputeRules.isLoss("LOST")).isTrue();
        assertThat(DisputeRules.isLoss("ACCEPTED")).isTrue();
        assertThat(DisputeRules.isLoss("WON")).isFalse();
    }
}
