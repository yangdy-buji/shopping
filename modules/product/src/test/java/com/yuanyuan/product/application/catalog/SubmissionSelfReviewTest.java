package com.yuanyuan.product.application.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** 产品审核须另一人（变更 iteration-5 #778）。 */
class SubmissionSelfReviewTest {

    @Test
    void submitterCannotApproveOwnSubmissionWhenRequired() {
        assertThat(SubmissionService.selfReview(7L, 7L, true)).isTrue();
    }

    @Test
    void otherReviewersSwitchOffAndAgentSubmissionsAreNotBlocked() {
        assertThat(SubmissionService.selfReview(7L, 8L, true)).isFalse();
        assertThat(SubmissionService.selfReview(7L, 7L, false)).isFalse();
        assertThat(SubmissionService.selfReview(null, 7L, true)).isFalse();
    }
}
