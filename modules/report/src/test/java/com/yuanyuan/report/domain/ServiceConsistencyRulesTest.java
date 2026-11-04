package com.yuanyuan.report.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 上门服务的钱货互锁组合 15–17（迭代 6 切片 6A，变更 iteration-5 #134）。 */
class ServiceConsistencyRulesTest {

    static final Instant NOW = Instant.parse("2026-11-04T12:00:00Z");
    static final ConsistencyRules.Durations DUR = VirtualConsistencyRulesTest.DUR;

    static ConsistencyRules.Facts facts(String status, ConsistencyRules.ServiceFact service) {
        return new ConsistencyRules.Facts(
                status,
                "PAID",
                null,
                new BigDecimal("400.00"),
                BigDecimal.ZERO,
                "NONE",
                BigDecimal.ZERO,
                NOW.minus(Duration.ofDays(3)),
                NOW.minus(Duration.ofDays(3)),
                NOW.minus(Duration.ofDays(2)),
                "COMPLETED".equals(status) ? NOW.minus(Duration.ofHours(1)) : null,
                "COMPLETED".equals(status) ? "AUTO" : null,
                null,
                null,
                1,
                false,
                "COMPLETED".equals(status) ? 0 : 1,
                false,
                false,
                List.of(),
                ConsistencyRules.CrossFacts.NONE,
                BigDecimal.ZERO,
                null,
                service);
    }

    @Test
    void completedOrderWithAnOpenOriginalWorkOrderIsFlagged() {
        assertThat(ConsistencyRules.check(facts("COMPLETED", new ConsistencyRules.ServiceFact(1, 0, 0)), DUR, NOW))
                .contains(15);
        assertThat(ConsistencyRules.check(facts("SHIPPED", new ConsistencyRules.ServiceFact(1, 0, 0)), DUR, NOW))
                .doesNotContain(15);
    }

    @Test
    void failedWithoutRefundAndRefundedButOpenAreFlagged() {
        assertThat(ConsistencyRules.check(facts("SHIPPED", new ConsistencyRules.ServiceFact(0, 1, 0)), DUR, NOW))
                .contains(16);
        assertThat(ConsistencyRules.check(facts("SHIPPED", new ConsistencyRules.ServiceFact(0, 0, 1)), DUR, NOW))
                .contains(17);
    }

    @Test
    void cleanServiceOrderHasNoServiceHits() {
        assertThat(ConsistencyRules.check(facts("SHIPPED", new ConsistencyRules.ServiceFact(1, 0, 0)), DUR, NOW))
                .doesNotContain(15, 16, 17);
    }
}
