package com.yuanyuan.aftersale.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** 强制退款双人复核规则（迭代 4 #123）。 */
class ForceRefundReviewRuleTest {

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    @Test
    void strictlyAboveThresholdNeedsReview() {
        assertThat(ForceRefundReviewRule.needsReview(d("500.00"), BigDecimal.ZERO, d("500.00")))
                .isFalse();
        assertThat(ForceRefundReviewRule.needsReview(d("500.01"), BigDecimal.ZERO, d("500.00")))
                .isTrue();
    }

    @Test
    void cumulativePerOrderPreventsSplitting() {
        assertThat(ForceRefundReviewRule.needsReview(d("250.00"), d("300.00"), d("500.00")))
                .isTrue();
        assertThat(ForceRefundReviewRule.needsReview(d("200.00"), d("300.00"), d("500.00")))
                .isFalse();
    }

    @Test
    void missingOrNegativeThresholdFallsBackToDefault() {
        assertThat(ForceRefundReviewRule.needsReview(d("600"), null, null)).isTrue();
        assertThat(ForceRefundReviewRule.needsReview(d("400"), null, d("-1"))).isFalse();
        assertThat(ForceRefundReviewRule.needsReview(null, null, d("0"))).isFalse();
        assertThat(ForceRefundReviewRule.needsReview(d("0.01"), null, d("0"))).isTrue();
    }

    @Test
    void reviewerMustDifferFromRequester() {
        assertThat(ForceRefundReviewRule.canReview(9L, 9L)).isFalse();
        assertThat(ForceRefundReviewRule.canReview(9L, 10L)).isTrue();
    }
}
