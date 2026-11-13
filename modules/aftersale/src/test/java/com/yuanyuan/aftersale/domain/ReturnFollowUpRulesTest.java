package com.yuanyuan.aftersale.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.domain.ReturnFollowUpRules.ExceptionReaction;
import com.yuanyuan.aftersale.domain.ReturnFollowUpRules.LabelFailure;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 退货跟进（变更 iteration-5 #711–#713）：面单失败重试与转客服（E28）、在途超时扫描判定（E29）、轨迹异常的处理（E30）。 */
class ReturnFollowUpRulesTest {

    static final Instant NOW = Instant.parse("2026-11-11T10:00:00Z");

    // ---------------------------------------------------------------- E28 面单失败

    @Test
    void retryableFailuresBackOffFiveThenFifteenMinutesThenGiveUp() {
        LabelFailure first = ReturnFollowUpRules.afterLabelFailure(1, true, NOW);
        assertThat(first.retryAt()).isEqualTo(NOW.plus(Duration.ofMinutes(5)));
        assertThat(first.giveUp()).isFalse();
        LabelFailure second = ReturnFollowUpRules.afterLabelFailure(2, true, NOW);
        assertThat(second.retryAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
        assertThat(second.giveUp()).isFalse();
        // 第 3 次仍失败：重试用尽，转客服
        LabelFailure third = ReturnFollowUpRules.afterLabelFailure(3, true, NOW);
        assertThat(third.retryAt()).isNull();
        assertThat(third.giveUp()).isTrue();
    }

    @Test
    void nonRetryableFailureGoesToCustomerServiceImmediately() {
        LabelFailure f = ReturnFollowUpRules.afterLabelFailure(1, false, NOW);
        assertThat(f.giveUp()).isTrue();
        assertThat(f.retryAt()).isNull();
    }

    @Test
    void failureReasonFromTheFulfillmentError() {
        // 履约 BizException details.reason（LabelFailReason 名）
        assertThat(ReturnFollowUpRules.labelFailReason(true, "CARRIER_REJECTED"))
                .isEqualTo("CARRIER_REJECTED");
        // 业务异常但没给原因（如发货单不存在）：按不可重试
        assertThat(ReturnFollowUpRules.labelFailReason(true, null)).isEqualTo(ReturnFollowUpRules.UNKNOWN_REASON);
        // 非业务异常（超时、渠道不可用、进程错误）：按渠道异常
        assertThat(ReturnFollowUpRules.labelFailReason(false, null)).isEqualTo(ReturnFollowUpRules.PROVIDER_ERROR);
    }

    // ---------------------------------------------------------------- E29 在途超时

    @Test
    void overdueReturnIsTransferredOnceRegardlessOfRefundState() {
        Instant past = NOW.minusSeconds(60);
        // 首扫即退已退款、货未到仓：转
        assertThat(ReturnFollowUpRules.inTransitOverdue(AftersaleStatus.REFUNDED, past, null, null, null, NOW))
                .isTrue();
        // 未退款（待验收在途）：转
        assertThat(ReturnFollowUpRules.inTransitOverdue(
                        AftersaleStatus.WAIT_SELLER_RECEIVE, past, null, null, null, NOW))
                .isTrue();
        // 退款中也转
        assertThat(ReturnFollowUpRules.inTransitOverdue(AftersaleStatus.REFUNDING, past, null, null, null, NOW))
                .isTrue();
        // 已签收：不转
        assertThat(ReturnFollowUpRules.inTransitOverdue(AftersaleStatus.REFUNDED, past, past, null, null, NOW))
                .isFalse();
        // 已转过：不重复
        assertThat(ReturnFollowUpRules.inTransitOverdue(AftersaleStatus.REFUNDED, past, null, null, past, NOW))
                .isFalse();
        // 未到期 / 没有在途截止：不转
        assertThat(ReturnFollowUpRules.inTransitOverdue(
                        AftersaleStatus.REFUNDED, NOW.plusSeconds(60), null, null, null, NOW))
                .isFalse();
        assertThat(ReturnFollowUpRules.inTransitOverdue(AftersaleStatus.REFUNDED, null, null, null, null, NOW))
                .isFalse();
        // 已验收（签收事件没来，仓库按实物先验收）：不转
        assertThat(ReturnFollowUpRules.inTransitOverdue(AftersaleStatus.REFUNDED, past, null, past, null, NOW))
                .isFalse();
        // 已关闭（买家撤销等，没有退款）：不转
        assertThat(ReturnFollowUpRules.inTransitOverdue(AftersaleStatus.CLOSED, past, null, null, null, NOW))
                .isFalse();
    }

    @Test
    void overdueSubjectFlagsRefundedButNotReceived() {
        assertThat(ReturnFollowUpRules.overdueSubject(true))
                .contains("refunded")
                .contains("not received");
        assertThat(ReturnFollowUpRules.overdueSubject(false)).doesNotContain("refunded");
    }

    // ---------------------------------------------------------------- E30 轨迹异常

    @Test
    void exceptionOnARefundedReturnGoesToCustomerServiceImmediately() {
        assertThat(ReturnFollowUpRules.onTrackException(AftersaleStatus.REFUNDED, true, "EXCEPTION"))
                .isEqualTo(ExceptionReaction.OPEN_CASE);
        assertThat(ReturnFollowUpRules.onTrackException(AftersaleStatus.REFUNDING, true, "RETURN_TO_SENDER"))
                .isEqualTo(ExceptionReaction.OPEN_CASE);
    }

    @Test
    void exceptionOnAnUnrefundedReturnOnlyRecordsUnlessItGoesBackToTheBuyer() {
        // 未退款：钱没出去，承运商异常多为临时，在途 14 天超时兜底转客服
        assertThat(ReturnFollowUpRules.onTrackException(AftersaleStatus.WAIT_SELLER_RECEIVE, false, "EXCEPTION"))
                .isEqualTo(ExceptionReaction.LOG_ONLY);
        // 退回发件人：包裹回到买家手里、不会到仓，转客服联系买家重新寄回
        assertThat(ReturnFollowUpRules.onTrackException(AftersaleStatus.WAIT_SELLER_RECEIVE, false, "RETURN_TO_SENDER"))
                .isEqualTo(ExceptionReaction.OPEN_CASE);
        // 已关闭：只记录
        assertThat(ReturnFollowUpRules.onTrackException(AftersaleStatus.CLOSED, false, "RETURN_TO_SENDER"))
                .isEqualTo(ExceptionReaction.LOG_ONLY);
    }

    @Test
    void caseSubjectsAreReadableWithoutInternalCodes() {
        // UAT 复核：系统工单主题不出现内部枚举（变更 iteration-5 #762）
        assertThat(ReturnFollowUpRules.labelFailedSubject("CARRIER_REJECTED"))
                .isEqualTo("Prepaid return label failed: the carrier rejected the label");
        assertThat(ReturnFollowUpRules.labelFailedSubject("PROVIDER_ERROR"))
                .isEqualTo("Prepaid return label failed: the label service was unavailable");
        assertThat(ReturnFollowUpRules.labelFailedSubject("SOMETHING_NEW"))
                .isEqualTo("Prepaid return label failed: unknown error");
        assertThat(ReturnFollowUpRules.labelFailedSubject(null))
                .isEqualTo("Prepaid return label failed: unknown error");

        assertThat(ReturnFollowUpRules.transferSubject(AftersaleStatus.WAIT_SELLER_RECEIVE, "IN_TRANSIT"))
                .isEqualTo("Aftersale needs attention: return on its way to the warehouse (in transit)");
        assertThat(ReturnFollowUpRules.transferSubject(AftersaleStatus.INTERCEPTING, "*"))
                .isEqualTo("Aftersale needs attention: shipment interception not confirmed");
        assertThat(ReturnFollowUpRules.transferSubject(AftersaleStatus.WAIT_SELLER_AUDIT, "UNMAPPED_NODE"))
                .isEqualTo("Aftersale needs attention: waiting for review");
        for (AftersaleStatus st : AftersaleStatus.values()) {
            for (String node : new String[] {
                "*", null, "IN_TRANSIT", "RECEIVED", "LOST_CHOICE", "RTS_CHOICE", "POLICY_REVIEW", "INR_REVIEW"
            }) {
                assertThat(ReturnFollowUpRules.transferSubject(st, node)).doesNotContainPattern("[A-Z]{2,}_[A-Z]");
            }
        }
    }
}
