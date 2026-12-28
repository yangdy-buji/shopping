package com.yuanyuan.aftersale.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.Responsibility;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.BuyerRisk;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.Decision;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.InrOutcome;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.LineTiming;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicyConfig;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicySnapshot;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.ReasonDef;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.Request;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 政策判定（窗口、节日延长、不可退、凭证、滥用名单、免退货、首扫即退、INR）。 */
class ReturnPolicyEngineTest {

    static final PolicyConfig CFG = PolicyConfig.defaults();
    static final Instant SIGNED = ZonedDateTime.parse("2026-09-10T12:00:00-07:00[America/Los_Angeles]")
            .toInstant();
    static final Instant PAID = SIGNED.minus(Duration.ofDays(5));
    static final LineTiming DELIVERED = new LineTiming(PAID, PAID.plus(Duration.ofDays(1)), SIGNED, null);
    static final LineTiming UNSHIPPED = new LineTiming(PAID, null, null, null);
    static final PolicySnapshot P30 = new PolicySnapshot(30, false, false, "v1");

    static ReasonDef reason(String code, Responsibility r, boolean evidence, AftersaleType... types) {
        return new ReasonDef(code, code, r, evidence, EnumSet.of(types[0], types), Set.of("GOODS"), true);
    }

    static final ReasonDef NO_LONGER =
            reason("NO_LONGER_NEEDED", Responsibility.BUYER, false, AftersaleType.RETURN_REFUND);
    static final ReasonDef DEFECTIVE = reason(
            "DEFECTIVE",
            Responsibility.SELLER,
            true,
            AftersaleType.RETURN_REFUND,
            AftersaleType.RESHIP,
            AftersaleType.REFUND_ONLY_SHIPPED);
    static final ReasonDef MISSING = reason(
            "MISSING_ITEM", Responsibility.SELLER, true, AftersaleType.REFUND_ONLY_SHIPPED, AftersaleType.RESHIP);
    static final ReasonDef WRONG =
            reason("WRONG_ITEM", Responsibility.SELLER, true, AftersaleType.RETURN_REFUND, AftersaleType.RESHIP);
    static final ReasonDef CHANGED =
            reason("CHANGED_MIND", Responsibility.BUYER, false, AftersaleType.REFUND_ONLY_UNSHIPPED);
    static final ReasonDef OTHER = reason("OTHER", Responsibility.BUYER, true, AftersaleType.REFUND_ONLY_SHIPPED);

    static Request req(AftersaleType type, ReasonDef r, LineTiming t, String amount, Instant now) {
        return new Request(type, r, 1, P30, t, BuyerRisk.LOW, Money.usd(amount), Quantity.of(1), true, null, now);
    }

    @Test
    void deadlinesStartAtDeliveryAndEndOfBusinessDay() {
        Instant d = ReturnPolicyEngine.returnDeadline(P30, DELIVERED, CFG);
        assertThat(d)
                .isEqualTo(ZonedDateTime.parse("2026-10-10T23:59:59.999-07:00[America/Los_Angeles]")
                        .toInstant());
        assertThat(ReturnPolicyEngine.returnDeadline(PolicySnapshot.DEFAULT, DELIVERED, CFG))
                .isEqualTo(d); // 默认 30 天
        assertThat(ReturnPolicyEngine.returnDeadline(P30, UNSHIPPED, CFG)).isNull();
        assertThat(ReturnPolicyEngine.qualityDeadline(P30, UNSHIPPED, CFG)).isNull();
        // 无签收时从自动完成起算
        LineTiming completed = new LineTiming(PAID, PAID, null, SIGNED);
        assertThat(ReturnPolicyEngine.returnDeadline(P30, completed, CFG)).isEqualTo(d);
        assertThat(ReturnPolicyEngine.qualityDeadline(P30, DELIVERED, CFG)).isAfter(d);
    }

    @Test
    void holidayOrdersExtendToJanuary31() {
        Instant paid = ZonedDateTime.parse("2026-11-20T10:00:00-08:00[America/Los_Angeles]")
                .toInstant();
        LineTiming t = new LineTiming(paid, paid, paid.plus(Duration.ofDays(3)), null);
        assertThat(ReturnPolicyEngine.returnDeadline(P30, t, CFG))
                .isEqualTo(ZonedDateTime.parse("2027-01-31T23:59:59.999-08:00[America/Los_Angeles]")
                        .toInstant());
        PolicyConfig off = new PolicyConfig(
                30,
                90,
                false,
                CFG.returnlessThreshold(),
                CFG.fastRefundMax(),
                CFG.inrWait(),
                CFG.inrAutoMax(),
                CFG.inrMaxCount90d(),
                CFG.labelFeeEstimate());
        assertThat(ReturnPolicyEngine.returnDeadline(P30, t, off)).isBefore(Instant.parse("2027-01-01T00:00:00Z"));
        // 12 月 31 日签收、延长不早于正常窗口
        Instant late = ZonedDateTime.parse("2026-12-31T10:00:00-08:00[America/Los_Angeles]")
                .toInstant();
        LineTiming t2 = new LineTiming(late, late, late, null);
        assertThat(ReturnPolicyEngine.returnDeadline(P30, t2, CFG))
                .isEqualTo(ZonedDateTime.parse("2027-01-31T23:59:59.999-08:00[America/Los_Angeles]")
                        .toInstant());
    }

    @Test
    void allowedTypesByLineState() {
        assertThat(ReturnPolicyEngine.allowedTypes(P30, UNSHIPPED, CFG, SIGNED))
                .containsExactly(AftersaleType.REFUND_ONLY_UNSHIPPED);
        assertThat(ReturnPolicyEngine.allowedTypes(P30, DELIVERED, CFG, SIGNED.plus(Duration.ofDays(1))))
                .containsExactly(AftersaleType.RETURN_REFUND, AftersaleType.REFUND_ONLY_SHIPPED, AftersaleType.RESHIP);
        assertThat(ReturnPolicyEngine.allowedTypes(
                        new PolicySnapshot(30, true, false, "v1"), DELIVERED, CFG, SIGNED.plus(Duration.ofDays(1))))
                .containsExactly(AftersaleType.REFUND_ONLY_SHIPPED, AftersaleType.RESHIP);
        assertThat(ReturnPolicyEngine.allowedTypes(P30, DELIVERED, CFG, SIGNED.plus(Duration.ofDays(120))))
                .isEmpty();
        // 已发货未签收：窗口未起算
        LineTiming inTransit = new LineTiming(PAID, PAID, null, null);
        assertThat(ReturnPolicyEngine.allowedTypes(P30, inTransit, CFG, SIGNED)).hasSize(3);
    }

    @Test
    void returnWithinWindowIsPolicyInWithPrepaidLabelChargedToBuyer() {
        Decision d = ReturnPolicyEngine.evaluate(
                req(AftersaleType.RETURN_REFUND, NO_LONGER, DELIVERED, "60.00", SIGNED.plus(Duration.ofDays(3))), CFG);
        assertThat(d.policyIn()).isTrue();
        assertThat(d.returnMethod()).isEqualTo(ReturnMethod.PREPAID_LABEL);
        assertThat(d.chargeLabel()).isTrue();
        assertThat(d.ruleHits()).contains("IN_WINDOW", "POLICY_IN");
        assertThat(d.deadline()).isNotNull();
    }

    @Test
    void sellerFaultReturnIsFreeAndQrCodeKeptWhenRequested() {
        Request r = new Request(
                AftersaleType.RETURN_REFUND,
                DEFECTIVE,
                1,
                P30,
                DELIVERED,
                BuyerRisk.LOW,
                Money.usd("60.00"),
                Quantity.of(1),
                true,
                ReturnMethod.QR_CODE,
                SIGNED.plus(Duration.ofDays(40)));
        Decision d = ReturnPolicyEngine.evaluate(r, CFG);
        assertThat(d.policyIn()).isTrue(); // 质量问题 90 天
        assertThat(d.returnMethod()).isEqualTo(ReturnMethod.QR_CODE);
        assertThat(d.chargeLabel()).isFalse();
    }

    @Test
    void freeReturnPolicyWaivesLabelFee() {
        Request r = new Request(
                AftersaleType.RETURN_REFUND,
                NO_LONGER,
                0,
                new PolicySnapshot(30, false, true, "v1"),
                DELIVERED,
                BuyerRisk.LOW,
                Money.usd("60.00"),
                Quantity.of(1),
                true,
                ReturnMethod.RETURNLESS,
                SIGNED.plus(Duration.ofDays(1)));
        Decision d = ReturnPolicyEngine.evaluate(r, CFG);
        assertThat(d.returnMethod()).isEqualTo(ReturnMethod.PREPAID_LABEL); // 请求免退货不成立时回到预付面单
        assertThat(d.chargeLabel()).isFalse();
    }

    @ParameterizedTest(name = "金额 {0} → 免退货 {1}")
    @CsvSource({"10.00, true", "7.50, true", "10.01, false", "60.00, false"})
    void returnlessBelowThresholdOrWhenShippingCostsMore(String amount, boolean returnless) {
        Decision d = ReturnPolicyEngine.evaluate(
                req(AftersaleType.RETURN_REFUND, NO_LONGER, DELIVERED, amount, SIGNED.plus(Duration.ofDays(1))), CFG);
        assertThat(d.returnMethod() == ReturnMethod.RETURNLESS).isEqualTo(returnless);
        assertThat(d.chargeLabel()).isEqualTo(!returnless);
    }

    @Test
    void abuseListedBuyerGoesToReviewAndGetsNoReturnless() {
        Request r = new Request(
                AftersaleType.RETURN_REFUND,
                NO_LONGER,
                0,
                P30,
                DELIVERED,
                new BuyerRisk("HIGH", true, 3),
                Money.usd("5.00"),
                Quantity.of(1),
                true,
                null,
                SIGNED.plus(Duration.ofDays(1)));
        Decision d = ReturnPolicyEngine.evaluate(r, CFG);
        assertThat(d.policyIn()).isFalse();
        assertThat(d.returnMethod()).isEqualTo(ReturnMethod.PREPAID_LABEL);
        assertThat(d.ruleHits()).contains("ABUSE_LISTED", "POLICY_OUT");
        // 未发货仅退款不受名单影响（先拦截后退）
        Request u = new Request(
                AftersaleType.REFUND_ONLY_UNSHIPPED,
                CHANGED,
                0,
                P30,
                UNSHIPPED,
                new BuyerRisk("HIGH", true, 3),
                Money.usd("5.00"),
                Quantity.of(1),
                true,
                null,
                SIGNED);
        assertThat(ReturnPolicyEngine.evaluate(u, CFG).policyIn()).isTrue();
    }

    @Test
    void hardRulesThrow() {
        Instant now = SIGNED.plus(Duration.ofDays(1));
        // 原因不适用
        assertThatThrownBy(() ->
                        ReturnPolicyEngine.evaluate(req(AftersaleType.RESHIP, NO_LONGER, DELIVERED, "1", now), CFG))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_REASON_INVALID");
        assertThatThrownBy(() -> ReturnPolicyEngine.evaluate(req(AftersaleType.RESHIP, null, DELIVERED, "1", now), CFG))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_REASON_INVALID");
        // 系统原因买家不可选
        ReasonDef system = new ReasonDef(
                "PACKAGE_LOST",
                "x",
                Responsibility.SELLER,
                false,
                EnumSet.of(AftersaleType.REFUND_ONLY_SHIPPED),
                Set.of("GOODS"),
                false);
        assertThatThrownBy(() -> ReturnPolicyEngine.evaluate(
                        req(AftersaleType.REFUND_ONLY_SHIPPED, system, DELIVERED, "1", now), CFG))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_REASON_INVALID");
        // 类型与发货状态不符：按哪一种给出可操作的文案（走查 FC-2，变更 5-#795）
        assertThatThrownBy(() -> ReturnPolicyEngine.evaluate(
                        req(AftersaleType.RETURN_REFUND, NO_LONGER, UNSHIPPED, "1", now), CFG))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_ELIGIBLE")
                .hasFieldOrPropertyWithValue("messageKey", "AFTERSALE_NOT_ELIGIBLE.typeNeedsUnshipped")
                .hasMessage("This item hasn't shipped yet. Choose “Refund only (not shipped)” instead.");
        assertThatThrownBy(() -> ReturnPolicyEngine.evaluate(
                        req(AftersaleType.REFUND_ONLY_UNSHIPPED, CHANGED, DELIVERED, "1", now), CFG))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_ELIGIBLE")
                .hasFieldOrPropertyWithValue("messageKey", "AFTERSALE_NOT_ELIGIBLE.typeNeedsShipped");
        // 缺凭证
        Request noEvidence = new Request(
                AftersaleType.RESHIP,
                MISSING,
                0,
                P30,
                DELIVERED,
                BuyerRisk.LOW,
                Money.usd("1"),
                Quantity.of(1),
                true,
                null,
                now);
        assertThatThrownBy(() -> ReturnPolicyEngine.evaluate(noEvidence, CFG))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_EVIDENCE_REQUIRED");
        // 只能仅退款
        Request refundOnly = new Request(
                AftersaleType.RETURN_REFUND,
                NO_LONGER,
                0,
                new PolicySnapshot(30, true, false, "v1"),
                DELIVERED,
                BuyerRisk.LOW,
                Money.usd("50"),
                Quantity.of(1),
                true,
                null,
                now);
        assertThatThrownBy(() -> ReturnPolicyEngine.evaluate(refundOnly, CFG))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_ELIGIBLE");
        // 不可无理由退
        Request nonReturnable = new Request(
                AftersaleType.RETURN_REFUND,
                NO_LONGER,
                0,
                new PolicySnapshot(0, false, false, "v1"),
                DELIVERED,
                BuyerRisk.LOW,
                Money.usd("50"),
                Quantity.of(1),
                true,
                null,
                now);
        assertThatThrownBy(() -> ReturnPolicyEngine.evaluate(nonReturnable, CFG))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_NOT_ELIGIBLE");
        // 超出窗口
        assertThatThrownBy(() -> ReturnPolicyEngine.evaluate(
                        req(AftersaleType.RETURN_REFUND, NO_LONGER, DELIVERED, "50", SIGNED.plus(Duration.ofDays(31))),
                        CFG))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_WINDOW_EXPIRED");
        assertThatThrownBy(() -> ReturnPolicyEngine.evaluate(
                        req(AftersaleType.RESHIP, DEFECTIVE, DELIVERED, "50", SIGNED.plus(Duration.ofDays(91))), CFG))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_WINDOW_EXPIRED");
    }

    /** 生鲜（cn-#145）：签收后 48 小时整截止（不延到业务日末），只有仅退款；无理由、退货、补发都不行。 */
    @Test
    void freshItemsAreRefundOnlyWithinTheHours() {
        PolicySnapshot fresh = new PolicySnapshot(0, false, false, "v1", 48);
        Instant end = SIGNED.plus(Duration.ofHours(48));
        assertThat(fresh.refundOnly()).isTrue();
        assertThat(ReturnPolicyEngine.qualityDeadline(fresh, DELIVERED, CFG)).isEqualTo(end);
        assertThat(ReturnPolicyEngine.allowedTypes(fresh, DELIVERED, CFG, end))
                .containsExactly(AftersaleType.REFUND_ONLY_SHIPPED);
        assertThat(ReturnPolicyEngine.allowedTypes(fresh, DELIVERED, CFG, end.plusMillis(1)))
                .isEmpty();
        assertThat(ReturnPolicyEngine.allowedTypes(fresh, UNSHIPPED, CFG, SIGNED))
                .containsExactly(AftersaleType.REFUND_ONLY_UNSHIPPED);

        java.util.function.BiFunction<AftersaleType, Instant, Request> ask = (type, now) -> new Request(
                type, DEFECTIVE, 1, fresh, DELIVERED, BuyerRisk.LOW, Money.usd("5"), Quantity.of(1), true, null, now);
        Decision d = ReturnPolicyEngine.evaluate(ask.apply(AftersaleType.REFUND_ONLY_SHIPPED, end), CFG);
        assertThat(d.policyIn()).isTrue();
        assertThat(d.deadline()).isEqualTo(end);
        assertThatThrownBy(() -> ReturnPolicyEngine.evaluate(
                        ask.apply(AftersaleType.REFUND_ONLY_SHIPPED, end.plusMillis(1)), CFG))
                .hasFieldOrPropertyWithValue("code", "AFTERSALE_WINDOW_EXPIRED");
        for (AftersaleType type : Set.of(AftersaleType.RETURN_REFUND, AftersaleType.RESHIP)) {
            assertThatThrownBy(() -> ReturnPolicyEngine.evaluate(ask.apply(type, SIGNED), CFG))
                    .hasFieldOrPropertyWithValue("messageKey", "AFTERSALE_NOT_ELIGIBLE.refundOnly");
        }
    }

    @Test
    void nonReturnableQualityReturnGoesToReview() {
        Request r = new Request(
                AftersaleType.RETURN_REFUND,
                DEFECTIVE,
                1,
                new PolicySnapshot(0, false, false, "v1"),
                DELIVERED,
                BuyerRisk.LOW,
                Money.usd("50"),
                Quantity.of(1),
                true,
                null,
                SIGNED.plus(Duration.ofDays(2)));
        Decision d = ReturnPolicyEngine.evaluate(r, CFG);
        assertThat(d.policyIn()).isFalse();
        assertThat(d.ruleHits()).contains("NON_RETURNABLE");
    }

    @Test
    void reshipAndRefundOnlyRules() {
        Instant now = SIGNED.plus(Duration.ofDays(2));
        Decision missing = ReturnPolicyEngine.evaluate(req(AftersaleType.RESHIP, MISSING, DELIVERED, "0", now), CFG);
        assertThat(missing.policyIn()).isTrue();
        assertThat(missing.reshipWithReturn()).isFalse();
        Decision wrong = ReturnPolicyEngine.evaluate(req(AftersaleType.RESHIP, WRONG, DELIVERED, "0", now), CFG);
        assertThat(wrong.reshipWithReturn()).isTrue();
        assertThat(wrong.returnMethod()).isEqualTo(ReturnMethod.PREPAID_LABEL);
        assertThat(wrong.chargeLabel()).isFalse();
        assertThat(ReturnPolicyEngine.evaluate(req(AftersaleType.RESHIP, DEFECTIVE, DELIVERED, "0", now), CFG)
                        .policyIn())
                .isFalse();
        assertThat(ReturnPolicyEngine.evaluate(
                                req(AftersaleType.REFUND_ONLY_SHIPPED, MISSING, DELIVERED, "30.00", now), CFG)
                        .policyIn())
                .isTrue();
        assertThat(ReturnPolicyEngine.evaluate(
                                req(AftersaleType.REFUND_ONLY_SHIPPED, DEFECTIVE, DELIVERED, "9.99", now), CFG)
                        .ruleHits())
                .contains("LOW_VALUE_RETURNLESS", "POLICY_IN");
        assertThat(ReturnPolicyEngine.evaluate(
                                req(AftersaleType.REFUND_ONLY_SHIPPED, DEFECTIVE, DELIVERED, "30.00", now), CFG)
                        .ruleHits())
                .contains("ABOVE_RETURNLESS_THRESHOLD", "POLICY_OUT");
        assertThat(ReturnPolicyEngine.evaluate(req(AftersaleType.REFUND_ONLY_SHIPPED, OTHER, DELIVERED, "3", now), CFG)
                        .policyIn())
                .isFalse();
        Request negotiation = new Request(
                AftersaleType.REFUND_ONLY_SHIPPED,
                DEFECTIVE,
                1,
                P30,
                DELIVERED,
                BuyerRisk.LOW,
                Money.usd("5.00"),
                Quantity.ZERO,
                true,
                null,
                now);
        assertThat(ReturnPolicyEngine.evaluate(negotiation, CFG).ruleHits()).contains("NEGOTIATED_AMOUNT");
        assertThat(ReturnPolicyEngine.evaluate(
                                req(AftersaleType.REFUND_ONLY_UNSHIPPED, CHANGED, UNSHIPPED, "5", now), CFG)
                        .deadline())
                .isNull();
    }

    @Test
    void fastRefundRequiresLowRiskNoFlagAndSmallAmount() {
        assertThat(ReturnPolicyEngine.fastRefund(BuyerRisk.LOW, Money.usd("100.00"), null, CFG))
                .isTrue();
        assertThat(ReturnPolicyEngine.fastRefund(BuyerRisk.LOW, Money.usd("100.01"), null, CFG))
                .isFalse();
        assertThat(ReturnPolicyEngine.fastRefund(BuyerRisk.LOW, Money.usd("10"), "DEST_MISMATCH", CFG))
                .isFalse();
        assertThat(ReturnPolicyEngine.fastRefund(new BuyerRisk("MEDIUM", false, 1), Money.usd("10"), null, CFG))
                .isFalse();
        assertThat(ReturnPolicyEngine.fastRefund(new BuyerRisk("LOW", true, 0), Money.usd("10"), null, CFG))
                .isFalse();
    }

    @Test
    void fastRefundWaitsForGiftsTheBuyerSendsBack() {
        // cn-#64：选了“退回赠品”的，首扫就退会在赠品没寄回时少扣钱（验收发现时退款已发出）；等到仓验收后再退
        assertThat(ReturnPolicyEngine.fastRefund(BuyerRisk.LOW, Money.usd("10"), null, CFG, false))
                .isTrue();
        assertThat(ReturnPolicyEngine.fastRefund(BuyerRisk.LOW, Money.usd("10"), null, CFG, true))
                .isFalse();
    }

    @Test
    void minimumReturnDaysFloorsShorterOfferWindows() {
        // 中国站七天无理由（cn-#64）：商品报价写的天数少于站点下限时按下限；签收当天不计，北京时间第 7 天 23:59:59.999 截止
        PolicySnapshot p3 = new PolicySnapshot(3, false, false, "v1");
        LineTiming t = new LineTiming(SIGNED.minus(Duration.ofDays(2)), SIGNED.minus(Duration.ofDays(1)), SIGNED, null);
        PolicyConfig floor7 = CFG.withMinReturnDays(7);
        Instant d3 = ReturnPolicyEngine.returnDeadline(p3, t, CFG);
        Instant d7 = ReturnPolicyEngine.returnDeadline(p3, t, floor7);
        assertThat(Duration.between(d3, d7)).isEqualTo(Duration.ofDays(4));
        // 下限不缩短更长的窗口，也不把“不可无理由退货”变成可退（截止仍按快照算，资格判定另看 nonReturnable）
        assertThat(ReturnPolicyEngine.returnDeadline(P30, t, floor7))
                .isEqualTo(ReturnPolicyEngine.returnDeadline(P30, t, CFG));
        assertThat(CFG.minReturnDays()).isZero();
    }

    @Test
    void inrOpensAfter48HoursOrPromisedDelivery() {
        assertThat(ReturnPolicyEngine.inrOpensAt(DELIVERED, null, CFG)).isEqualTo(SIGNED.plus(Duration.ofHours(48)));
        LineTiming inTransit = new LineTiming(PAID, PAID, null, null);
        Instant promised = PAID.plus(Duration.ofDays(6));
        assertThat(ReturnPolicyEngine.inrOpensAt(inTransit, promised, CFG)).isEqualTo(promised);
        assertThat(ReturnPolicyEngine.inrOpensAt(inTransit, null, CFG)).isEqualTo(PAID.plus(Duration.ofDays(14)));
        assertThat(ReturnPolicyEngine.inrOpensAt(UNSHIPPED, null, CFG)).isNull();
    }

    @ParameterizedTest(name = "证明 {0}、风险 {1}、名单 {2}、次数 {3}、金额 {4} → {5}")
    @CsvSource({
        "false, LOW, false, 0, 50.00, AUTO",
        "true, LOW, false, 0, 50.00, REVIEW",
        "false, MEDIUM, false, 0, 50.00, REVIEW",
        "false, LOW, true, 0, 50.00, REVIEW",
        "false, LOW, false, 2, 50.00, REVIEW",
        "false, LOW, false, 0, 100.01, REVIEW"
    })
    void inrJudgement(boolean proof, String level, boolean listed, int count, String amount, InrOutcome expected) {
        assertThat(ReturnPolicyEngine.judgeInr(proof, new BuyerRisk(level, listed, count), Money.usd(amount), CFG))
                .isEqualTo(expected);
    }

    @Test
    void chargeLabelOnlyForBuyerFaultPlatformLabels() {
        assertThat(ReturnPolicyEngine.chargeLabel(Responsibility.BUYER, P30, ReturnMethod.BUYER_SELF))
                .isFalse();
        assertThat(ReturnPolicyEngine.chargeLabel(Responsibility.BUYER, P30, null))
                .isFalse();
        assertThat(ReturnPolicyEngine.chargeLabel(Responsibility.BUYER, P30, ReturnMethod.QR_CODE))
                .isTrue();
        assertThat(PolicySnapshot.DEFAULT.nonReturnable()).isFalse();
    }
}
