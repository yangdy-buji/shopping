package com.yuanyuan.aftersale.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.aftersale.api.AftersaleRecallApi.RecallLineStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.domain.RecallClaimRules.Route;
import com.yuanyuan.common.BizException;
import org.junit.jupiter.api.Test;

class RecallClaimRulesTest {

    @Test
    void initialStatusFollowsShipmentAndRefundability() {
        assertThat(RecallClaimRules.initialStatus(false, true, false)).isEqualTo(RecallLineStatus.AUTO_REFUND);
        assertThat(RecallClaimRules.initialStatus(true, true, false)).isEqualTo(RecallLineStatus.ELIGIBLE);
        assertThat(RecallClaimRules.initialStatus(true, false, false)).isEqualTo(RecallLineStatus.SKIPPED);
        assertThat(RecallClaimRules.initialStatus(true, true, true)).isEqualTo(RecallLineStatus.SKIPPED);
        assertThat(RecallClaimRules.initialStatus(false, true, true)).isEqualTo(RecallLineStatus.SKIPPED);
    }

    @Test
    void remedyDecidesTheRouteAndOnlyRefundIsAutoApproved() {
        assertThat(RecallClaimRules.route(RecallLineStatus.ELIGIBLE, "REFUND", " refund "))
                .isEqualTo(Route.REFUND_RETURNLESS);
        assertThat(RecallClaimRules.route(RecallLineStatus.ELIGIBLE, "REPLACE", "REPLACE"))
                .isEqualTo(Route.RESHIP_REVIEW);
        assertThat(RecallClaimRules.route(RecallLineStatus.ELIGIBLE, "REPAIR", "REPAIR"))
                .isEqualTo(Route.CS_CASE);
        assertThat(RecallClaimRules.type(Route.REFUND_RETURNLESS)).isEqualTo(AftersaleType.REFUND_ONLY_SHIPPED);
        assertThat(RecallClaimRules.type(Route.RESHIP_REVIEW)).isEqualTo(AftersaleType.RESHIP);
        assertThat(RecallClaimRules.type(Route.CS_CASE)).isNull();
        assertThat(RecallClaimRules.autoApprove(Route.REFUND_RETURNLESS)).isTrue();
        assertThat(RecallClaimRules.autoApprove(Route.RESHIP_REVIEW)).isFalse();
    }

    @Test
    void onlyEligibleLinesWithTheRecallRemedyCanBeClaimed() {
        assertThatThrownBy(() -> RecallClaimRules.route(RecallLineStatus.CLAIMED, "REFUND", "REFUND"))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_ELIGIBLE");
        assertThatThrownBy(() -> RecallClaimRules.route(RecallLineStatus.AUTO_REFUND, "REFUND", "REFUND"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> RecallClaimRules.route(RecallLineStatus.ELIGIBLE, "REPAIR", "REFUND"))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("messageKey", "AFTERSALE_NOT_ELIGIBLE.recallRemedy");
        assertThatThrownBy(() -> RecallClaimRules.route(RecallLineStatus.ELIGIBLE, "REFUND", null))
                .isInstanceOf(BizException.class);
        assertThat(RecallClaimRules.claimable(RecallLineStatus.ELIGIBLE)).isTrue();
        assertThat(RecallClaimRules.claimable(RecallLineStatus.SKIPPED)).isFalse();
    }
}
