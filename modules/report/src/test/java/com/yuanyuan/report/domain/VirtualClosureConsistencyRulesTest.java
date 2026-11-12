package com.yuanyuan.report.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.model.FulfillmentType;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 组合 4 按履约类型区分（变更 iteration-5 #720，UAT E17）：券码 / 凭证子单发放时也写 outbound_at，未核销、未查看时全额退款关单是设计允许的，
 * 不算“已出库却关闭”；已核销 / 已查看后关单仍命中 4（同时命中 13）；实物不变。
 */
class VirtualClosureConsistencyRulesTest {

    static final ConsistencyRules.Durations DUR = ConsistencyRulesTest.DUR;
    static final Instant NOW = ConsistencyRulesTest.NOW;
    static final BigDecimal PAY = new BigDecimal("41.16");

    /** 已付款、全额退款（账本 = 实付）、已关闭、出库时间已写（发放 / 出库）的子单。 */
    static ConsistencyRules.Facts closedFullyRefunded(FulfillmentType type, ConsistencyRules.VirtualFact v) {
        return new ConsistencyRules.Facts(
                "CLOSED",
                "PAID",
                null,
                PAY,
                PAY,
                "FULL",
                PAY,
                NOW.minus(Duration.ofDays(2)),
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                false,
                0,
                false,
                false,
                List.of(),
                new ConsistencyRules.CrossFacts(
                        List.of(),
                        List.of(new ConsistencyRules.AftersaleFact(
                                "AS1", "REFUND_ONLY_SHIPPED", "REFUNDED", "SUCCEEDED")),
                        List.of(),
                        null),
                BigDecimal.ZERO,
                v,
                null,
                type);
    }

    @Test
    void physicalOrderClosedAfterOutboundStillViolates4() {
        ConsistencyRules.Facts f = closedFullyRefunded(FulfillmentType.PHYSICAL, null);
        assertThat(ConsistencyRules.check(f, DUR, NOW)).contains(4);
    }

    @Test
    void unusedVoucherFullyRefundedAndClosedIsAllowed() {
        // dev 上 S211801929873139712206 的形态：4 次全退（refunded_uses = 4）、REFUNDED、未核销
        ConsistencyRules.Facts f =
                closedFullyRefunded(FulfillmentType.VOUCHER, new ConsistencyRules.VirtualFact(1, 0, false, true));
        assertThat(ConsistencyRules.check(f, DUR, NOW)).doesNotContain(4, 13);
    }

    @Test
    void redeemedVoucherClosedViolates4And13() {
        ConsistencyRules.Facts f =
                closedFullyRefunded(FulfillmentType.VOUCHER, new ConsistencyRules.VirtualFact(1, 0, true, true));
        assertThat(ConsistencyRules.check(f, DUR, NOW)).contains(4, 13);
    }

    @Test
    void credentialClosedBeforeViewingIsAllowedButNotAfterViewing() {
        ConsistencyRules.Facts unviewed =
                closedFullyRefunded(FulfillmentType.CREDENTIAL, new ConsistencyRules.VirtualFact(1, 0, false, true));
        assertThat(ConsistencyRules.check(unviewed, DUR, NOW)).doesNotContain(4, 13);
        ConsistencyRules.Facts viewed =
                closedFullyRefunded(FulfillmentType.CREDENTIAL, new ConsistencyRules.VirtualFact(1, 0, true, true));
        assertThat(ConsistencyRules.check(viewed, DUR, NOW)).contains(4, 13);
    }

    @Test
    void virtualOrderWithoutEntitlementFactsStaysConservative() {
        ConsistencyRules.Facts f = closedFullyRefunded(FulfillmentType.VOUCHER, null);
        assertThat(ConsistencyRules.check(f, DUR, NOW)).contains(4);
    }

    @Test
    void virtualOrderStillNeedsFullRefundToClose() {
        ConsistencyRules.Facts full =
                closedFullyRefunded(FulfillmentType.VOUCHER, new ConsistencyRules.VirtualFact(1, 0, false, true));
        BigDecimal part = new BigDecimal("20.00");
        ConsistencyRules.Facts partial = new ConsistencyRules.Facts(
                full.status(),
                full.payStatus(),
                full.deliveryBy(),
                full.payAmount(),
                part,
                "PARTIAL",
                part,
                full.outboundAt(),
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                false,
                0,
                false,
                false,
                List.of(),
                full.cross(),
                BigDecimal.ZERO,
                full.virtual(),
                null,
                FulfillmentType.VOUCHER);
        assertThat(ConsistencyRules.check(partial, DUR, NOW)).contains(4);
    }

    @Test
    void serviceAppointmentIsNotExempted() {
        assertThat(ConsistencyRules.check(
                        closedFullyRefunded(
                                FulfillmentType.SERVICE_APPOINTMENT,
                                new ConsistencyRules.VirtualFact(1, 0, false, true)),
                        DUR,
                        NOW))
                .contains(4);
    }

    @Test
    void legacyConstructorDefaultsToPhysical() {
        ConsistencyRules.Facts f = ConsistencyRulesTest.healthy();
        assertThat(f.fulfillmentType()).isEqualTo(FulfillmentType.PHYSICAL);
    }
}
