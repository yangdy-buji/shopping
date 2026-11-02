package com.yuanyuan.cs.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.cs.api.CompensationStatus;
import com.yuanyuan.cs.api.CompensationType;
import com.yuanyuan.cs.api.PayoutMethod;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** 赔付审批级别（阈值含边界、30 天累计升级）、赔付单状态与审批人规则、买家令牌。 */
class CompensationRulesTest {

    static final List<ApprovalPolicy.Rule> GOODWILL_RULES = List.of(
            new ApprovalPolicy.Rule(new BigDecimal("200.00"), 2),
            new ApprovalPolicy.Rule(new BigDecimal("20.00"), 1),
            new ApprovalPolicy.Rule(new BigDecimal("9999999999999999.99"), 3));

    static int level(String amount, String before) {
        return ApprovalPolicy.level(
                CompensationType.GOODWILL,
                new BigDecimal(amount),
                GOODWILL_RULES,
                before == null ? null : new BigDecimal(before));
    }

    @Test
    void thresholdsAreInclusive() {
        assertThat(level("20.00", "0")).isEqualTo(1);
        assertThat(level("20.01", "0")).isEqualTo(2);
        assertThat(level("200.00", null)).isEqualTo(3); // 200 本笔即超 30 天 $100，升一级
        assertThat(level("100.00", "0")).isEqualTo(2);
        assertThat(level("200.01", "0")).isEqualTo(3);
    }

    @Test
    void goodwillOver100InThirtyDaysRaisesOneLevelCappedAtThree() {
        assertThat(level("10.00", "90.00")).isEqualTo(1); // 合计 100，不升
        assertThat(level("10.00", "90.01")).isEqualTo(2); // 合计 100.01，升一级
        assertThat(level("150.00", "0")).isEqualTo(3);
        assertThat(level("500.00", "500.00")).isEqualTo(3);
    }

    @Test
    void nonGoodwillWithoutRulesNeedsDualReview() {
        assertThat(ApprovalPolicy.level(CompensationType.COUNTERFEIT_MULTIPLE, new BigDecimal("5.00"), List.of(), null))
                .isEqualTo(3);
        // 非安抚不按 30 天累计升级
        assertThat(ApprovalPolicy.level(
                        CompensationType.OTHER,
                        new BigDecimal("5.00"),
                        List.of(new ApprovalPolicy.Rule(new BigDecimal("50.00"), 1)),
                        new BigDecimal("1000")))
                .isEqualTo(1);
    }

    @Test
    void levelOneIsSelfApprovedOnCreate() {
        CompensationOrder o = CompensationOrder.create(7, 1, PayoutMethod.COUPON);
        assertThat(o.status()).isEqualTo(CompensationStatus.APPROVED);
        assertThat(o.approvedBy()).isEqualTo(7L);
        assertThat(CompensationOrder.create(7, 2, PayoutMethod.COUPON).status())
                .isEqualTo(CompensationStatus.PENDING_APPROVAL);
        assertThatThrownBy(() -> CompensationOrder.create(7, 4, PayoutMethod.COUPON))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void levelTwoNeedsAnotherApproverWithQuota() {
        CompensationOrder o = CompensationOrder.create(7, 2, PayoutMethod.COUPON);
        code(() -> o.approve(7, 3), "CS_COMPENSATION_APPROVER_INVALID");
        code(() -> o.approve(8, 1), "CS_COMPENSATION_LEVEL_EXCEEDED");
        assertThat(o.approve(8, 2)).isTrue();
        assertThat(o.status()).isEqualTo(CompensationStatus.APPROVED);
        code(() -> o.approve(9, 3), "CS_COMPENSATION_STATE");
        o.markCouponIssued(55);
        assertThat(o.status()).isEqualTo(CompensationStatus.PAID);
        assertThat(o.couponId()).isEqualTo(55L);
        code(() -> o.markCouponIssued(56), "CS_COMPENSATION_STATE");
    }

    @Test
    void levelThreeNeedsTwoDistinctReviewers() {
        CompensationOrder o = CompensationOrder.create(7, 3, PayoutMethod.MANUAL_PAYOUT);
        assertThat(o.approve(8, 3)).isFalse();
        assertThat(o.status()).isEqualTo(CompensationStatus.PENDING_APPROVAL);
        code(() -> o.approve(8, 3), "CS_COMPENSATION_APPROVER_INVALID");
        code(() -> o.approve(7, 3), "CS_COMPENSATION_APPROVER_INVALID");
        assertThat(o.approve(9, 3)).isTrue();
        assertThat(o.secondApprovedBy()).isEqualTo(9L);
        // 人工打款：首次登记发事件（返回 true）
        code(() -> o.markCouponIssued(1), "CS_COMPENSATION_STATE");
        code(o::switchToManual, "CS_COMPENSATION_SWITCH_DENIED");
        assertThat(o.registerPayout("W-1")).isTrue();
        assertThat(o.status()).isEqualTo(CompensationStatus.PAID);
        code(() -> o.registerPayout("W-2"), "CS_COMPENSATION_STATE");
    }

    @Test
    void rejectAndSwitchToManual() {
        CompensationOrder r = CompensationOrder.create(7, 2, PayoutMethod.COUPON);
        code(() -> r.reject(7, 3), "CS_COMPENSATION_APPROVER_INVALID");
        code(() -> r.reject(8, 1), "CS_COMPENSATION_LEVEL_EXCEEDED");
        r.reject(8, 2);
        assertThat(r.status()).isEqualTo(CompensationStatus.REJECTED);
        code(() -> r.reject(8, 2), "CS_COMPENSATION_STATE");

        CompensationOrder o = CompensationOrder.create(7, 1, PayoutMethod.COUPON);
        code(o::switchToManual, "CS_COMPENSATION_SWITCH_DENIED"); // 未发券
        code(() -> o.registerPayout("x"), "CS_COMPENSATION_STATE"); // 券方式不能直接登记打款
        o.markCouponIssued(5);
        o.switchToManual();
        assertThat(o.status()).isEqualTo(CompensationStatus.PENDING_PAYOUT);
        assertThat(o.payoutMethod()).isEqualTo(PayoutMethod.MANUAL_PAYOUT);
        assertThat(o.switchedFromCoupon()).isTrue();
        // 改发放方式后的登记不重发 CompensationPaid
        assertThat(o.registerPayout("W-9")).isFalse();
        assertThat(o.payoutRef()).isEqualTo("W-9");
        assertThat(o.createdBy()).isEqualTo(7L);
        assertThat(o.approvalLevel()).isEqualTo(1);
    }

    @Test
    void buyerTokenSignsAndRejectsTamperingAndExpiry() {
        byte[] key = new byte[32];
        java.util.Arrays.fill(key, (byte) 7);
        Instant now = Instant.parse("2026-12-10T18:00:00Z");
        String t = BuyerToken.sign(key, 42, "S100", now.plus(Duration.ofHours(1)));
        BuyerToken.Claims c = BuyerToken.verify(key, t, now).orElseThrow();
        assertThat(c.buyerId()).isEqualTo(42);
        assertThat(c.orderNo()).isEqualTo("S100");
        assertThat(BuyerToken.verify(key, BuyerToken.sign(key, 42, null, now.plusSeconds(5)), now)
                        .orElseThrow()
                        .orderNo())
                .isNull();
        assertThat(BuyerToken.verify(key, t, now.plus(Duration.ofHours(2)))).isEmpty();
        assertThat(BuyerToken.verify(new byte[32], t, now)).isEmpty();
        String forged = BuyerToken.sign(key, 43, "S100", now.plusSeconds(60)).split("\\.")[0] + "." + t.split("\\.")[1];
        assertThat(BuyerToken.verify(key, forged, now)).isEmpty();
        assertThat(BuyerToken.verify(key, null, now)).isEmpty();
        assertThat(BuyerToken.verify(key, "nodot", now)).isEmpty();
        assertThat(BuyerToken.verify(key, ".abc", now)).isEmpty();
    }

    static void code(ThrowingCallable call, String code) {
        assertThatThrownBy(call)
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(code);
    }
}
