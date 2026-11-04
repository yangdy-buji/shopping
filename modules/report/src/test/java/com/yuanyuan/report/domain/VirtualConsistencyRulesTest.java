package com.yuanyuan.report.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 虚拟子单的钱货互锁组合 13、14 与组合 5 的完成口径（迭代 5 切片 5A，变更 iteration-5 #23）。 */
class VirtualConsistencyRulesTest {

    static final ConsistencyRules.Durations DUR = ConsistencyRulesTest.DUR;
    static final Instant NOW = ConsistencyRulesTest.NOW;

    static ConsistencyRules.Facts virtual(
            String status,
            String refundStatus,
            BigDecimal refunded,
            String completeType,
            ConsistencyRules.VirtualFact v,
            List<ConsistencyRules.AftersaleFact> aftersales) {
        return new ConsistencyRules.Facts(
                status,
                "PAID",
                null,
                new BigDecimal("40.00"),
                refunded,
                refundStatus,
                refunded,
                NOW.minus(Duration.ofDays(1)),
                NOW.minus(Duration.ofDays(1)),
                null,
                "COMPLETED".equals(status) ? NOW.minus(Duration.ofHours(1)) : null,
                completeType,
                null,
                null,
                1,
                false,
                0,
                false,
                false,
                List.of(),
                new ConsistencyRules.CrossFacts(List.of(), aftersales, List.of(), null),
                BigDecimal.ZERO,
                v);
    }

    @Test
    void settledVirtualCompletionIsNotJudgedByDeliveryTime() {
        ConsistencyRules.Facts f = virtual(
                "COMPLETED",
                "PARTIAL",
                new BigDecimal("30.00"),
                "VIRTUAL_SETTLED",
                new ConsistencyRules.VirtualFact(1, 0, true, true),
                List.of());
        assertThat(ConsistencyRules.check(f, DUR, NOW)).isEmpty();
    }

    @Test
    void closedButValueDeliveredOrStillUsable() {
        ConsistencyRules.Facts used = virtual(
                "CLOSED",
                "FULL",
                new BigDecimal("40.00"),
                null,
                new ConsistencyRules.VirtualFact(1, 0, true, true),
                List.of());
        assertThat(ConsistencyRules.check(used, DUR, NOW)).contains(13);
        ConsistencyRules.Facts usable = virtual(
                "CLOSED",
                "FULL",
                new BigDecimal("40.00"),
                null,
                new ConsistencyRules.VirtualFact(1, 1, false, false),
                List.of());
        assertThat(ConsistencyRules.check(usable, DUR, NOW)).contains(13);
        ConsistencyRules.Facts ok = virtual(
                "CLOSED",
                "FULL",
                new BigDecimal("40.00"),
                null,
                new ConsistencyRules.VirtualFact(1, 0, false, true),
                List.of());
        assertThat(ConsistencyRules.check(ok, DUR, NOW)).doesNotContain(13);
    }

    @Test
    void fullyRefundedWithoutOpenAftersaleMustNotKeepUsableUnits() {
        ConsistencyRules.Facts f = virtual(
                "SHIPPED",
                "FULL",
                new BigDecimal("40.00"),
                null,
                new ConsistencyRules.VirtualFact(2, 1, false, false),
                List.of());
        assertThat(ConsistencyRules.check(f, DUR, NOW)).contains(13);
        ConsistencyRules.Facts inProgress = virtual(
                "SHIPPED",
                "FULL",
                new BigDecimal("40.00"),
                null,
                new ConsistencyRules.VirtualFact(2, 1, false, false),
                List.of(new ConsistencyRules.AftersaleFact("AS1", "REFUND_ONLY_SHIPPED", "REFUNDING", null)));
        assertThat(ConsistencyRules.check(inProgress, DUR, NOW)).doesNotContain(13);
    }

    @Test
    void completedWithoutSettledRightsOrShippedWithoutIssue() {
        ConsistencyRules.Facts early = virtual(
                "COMPLETED",
                "NONE",
                BigDecimal.ZERO,
                "VIRTUAL_SETTLED",
                new ConsistencyRules.VirtualFact(1, 1, true, false),
                List.of());
        assertThat(ConsistencyRules.check(early, DUR, NOW)).containsExactly(14);
        ConsistencyRules.Facts notIssued = virtual(
                "SHIPPED",
                "NONE",
                BigDecimal.ZERO,
                null,
                new ConsistencyRules.VirtualFact(0, 0, false, false),
                List.of());
        assertThat(ConsistencyRules.check(notIssued, DUR, NOW)).containsExactly(14);
    }

    @Test
    void expiredVoucherWhoseAutoRefundNeverStarted() {
        ConsistencyRules.Facts f = virtual(
                "SHIPPED",
                "NONE",
                BigDecimal.ZERO,
                null,
                new ConsistencyRules.VirtualFact(1, 0, false, false, 1),
                List.of());
        assertThat(ConsistencyRules.check(f, DUR, NOW)).containsExactly(14);
    }
}
