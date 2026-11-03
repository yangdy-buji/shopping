package com.yuanyuan.report.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.model.DeliveryBy;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 钱货互锁禁止组合（迁自交易模块 Iteration3DomainTest，迭代 4 补齐 2、7、8、10 与 9 的支付部分）。 */
class ConsistencyRulesTest {

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    // ---------------------------------------------------------------- 禁止组合

    static final ConsistencyRules.Durations DUR = new ConsistencyRules.Durations(
            Duration.ofDays(7), Duration.ofDays(7), Duration.ofDays(10), Duration.ofDays(5));
    static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");

    static ConsistencyRules.Facts healthy() {
        return new ConsistencyRules.Facts(
                "SHIPPED",
                "PAID",
                DeliveryBy.PLATFORM,
                d("50.00"),
                d("0"),
                "NONE",
                d("0"),
                NOW.minus(Duration.ofDays(3)),
                NOW.minus(Duration.ofDays(3)),
                null,
                null,
                null,
                NOW.minus(Duration.ofDays(4)),
                null,
                1,
                false,
                0,
                false,
                false,
                List.of(new ConsistencyRules.DeliveryFact("SHIPPED", 1, null)),
                ConsistencyRules.CrossFacts.NONE);
    }

    static ConsistencyRules.Facts with(ConsistencyRules.Facts f, java.util.function.UnaryOperator<Object[]> change) {
        Object[] a = {
            f.status(),
            f.payStatus(),
            f.deliveryBy(),
            f.payAmount(),
            f.refundedAmount(),
            f.refundStatus(),
            f.ledgerRefunded(),
            f.outboundAt(),
            f.shippedAt(),
            f.deliveredAt(),
            f.completedAt(),
            f.completeType(),
            f.promisedShipBy(),
            f.promisedDeliveryLatest(),
            f.addressVersion(),
            f.cancelRequested(),
            f.holdCount(),
            f.componentOverRefunded(),
            f.forwardPickedUp(),
            f.deliveries(),
            f.cross()
        };
        a = change.apply(a);
        @SuppressWarnings("unchecked")
        List<ConsistencyRules.DeliveryFact> ds = (List<ConsistencyRules.DeliveryFact>) a[19];
        return new ConsistencyRules.Facts(
                (String) a[0],
                (String) a[1],
                (DeliveryBy) a[2],
                (BigDecimal) a[3],
                (BigDecimal) a[4],
                (String) a[5],
                (BigDecimal) a[6],
                (Instant) a[7],
                (Instant) a[8],
                (Instant) a[9],
                (Instant) a[10],
                (String) a[11],
                (Instant) a[12],
                (Instant) a[13],
                (Integer) a[14],
                (Boolean) a[15],
                (Integer) a[16],
                (Boolean) a[17],
                (Boolean) a[18],
                ds,
                (ConsistencyRules.CrossFacts) a[20]);
    }

    @Test
    void disputeLostClosedOrderCountsChargebackAsRefunded() {
        // 拒付败诉取消的未出库子单（变更 iteration-4 #130）：账本已退 0、refund_status NONE，拒付扣回 = 实付 → 不命中组合 4
        ConsistencyRules.Facts base = with(healthy(), a -> {
            a[0] = "CLOSED";
            a[5] = "CHARGEBACK";
            a[7] = null;
            a[8] = null;
            a[19] = List.of(new ConsistencyRules.DeliveryFact("INTERCEPTED", 1, null));
            return a;
        });
        ConsistencyRules.Facts closed = new ConsistencyRules.Facts(
                base.status(),
                base.payStatus(),
                base.deliveryBy(),
                base.payAmount(),
                base.refundedAmount(),
                base.refundStatus(),
                base.ledgerRefunded(),
                base.outboundAt(),
                base.shippedAt(),
                base.deliveredAt(),
                base.completedAt(),
                base.completeType(),
                base.promisedShipBy(),
                base.promisedDeliveryLatest(),
                base.addressVersion(),
                base.cancelRequested(),
                base.holdCount(),
                base.componentOverRefunded(),
                base.forwardPickedUp(),
                base.deliveries(),
                base.cross(),
                d("50.00"));
        assertThat(ConsistencyRules.check(closed, DUR, NOW)).doesNotContain(4);
        // 部分扣回仍命中
        ConsistencyRules.Facts partial = new ConsistencyRules.Facts(
                base.status(),
                base.payStatus(),
                base.deliveryBy(),
                base.payAmount(),
                base.refundedAmount(),
                base.refundStatus(),
                base.ledgerRefunded(),
                base.outboundAt(),
                base.shippedAt(),
                base.deliveredAt(),
                base.completedAt(),
                base.completeType(),
                base.promisedShipBy(),
                base.promisedDeliveryLatest(),
                base.addressVersion(),
                base.cancelRequested(),
                base.holdCount(),
                base.componentOverRefunded(),
                base.forwardPickedUp(),
                base.deliveries(),
                base.cross(),
                d("20.00"));
        assertThat(ConsistencyRules.check(partial, DUR, NOW)).contains(4);
        // 旧构造无拒付扣回
        assertThat(ConsistencyRules.check(base, DUR, NOW)).contains(4);
        // 拒付扣回足额但 refund_status 没有记 CHARGEBACK
        ConsistencyRules.Facts wrongStatus = new ConsistencyRules.Facts(
                base.status(),
                base.payStatus(),
                base.deliveryBy(),
                base.payAmount(),
                base.refundedAmount(),
                "NONE",
                base.ledgerRefunded(),
                base.outboundAt(),
                base.shippedAt(),
                base.deliveredAt(),
                base.completedAt(),
                base.completeType(),
                base.promisedShipBy(),
                base.promisedDeliveryLatest(),
                base.addressVersion(),
                base.cancelRequested(),
                base.holdCount(),
                base.componentOverRefunded(),
                base.forwardPickedUp(),
                base.deliveries(),
                base.cross(),
                d("50.00"));
        assertThat(ConsistencyRules.check(wrongStatus, DUR, NOW)).contains(4);
    }

    @Test
    void healthyOrderHasNoViolation() {
        assertThat(ConsistencyRules.check(healthy(), DUR, NOW)).isEmpty();
    }

    @Test
    void forbiddenCombinations() {
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[1] = "UNPAID";
                            return a;
                        }),
                        DUR,
                        NOW))
                .contains(1);
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[18] = true;
                            a[19] = List.of(new ConsistencyRules.DeliveryFact("INTERCEPTED", 1, null));
                            return a;
                        }),
                        DUR,
                        NOW))
                .contains(3);
        // 4：关单但退款账本 < 实付；已出库却关单；账本与 refund_status 不一致
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[0] = "CLOSED";
                            a[7] = null;
                            a[19] = List.of();
                            return a;
                        }),
                        DUR,
                        NOW))
                .containsExactly(4);
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[0] = "CLOSED";
                            a[4] = d("50.00");
                            a[5] = "FULL";
                            a[6] = d("50.00");
                            return a;
                        }),
                        DUR,
                        NOW))
                .contains(4);
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[4] = d("10.00");
                            a[5] = "PARTIAL";
                            a[6] = d("10.00");
                            return a;
                        }),
                        DUR,
                        NOW))
                .isEmpty();
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[4] = d("10.00");
                            a[5] = "FULL";
                            a[6] = d("10.00");
                            return a;
                        }),
                        DUR,
                        NOW))
                .contains(4);
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[4] = d("9.00");
                            a[6] = d("10.00");
                            return a;
                        }),
                        DUR,
                        NOW))
                .contains(4);
        // 5 / 6：自动完成
        Instant delivered = NOW.minus(Duration.ofDays(8));
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[0] = "COMPLETED";
                            a[9] = delivered;
                            a[10] = delivered.plus(Duration.ofDays(7));
                            a[11] = "DELIVERED_PLUS_N";
                            return a;
                        }),
                        DUR,
                        NOW))
                .isEmpty();
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[0] = "COMPLETED";
                            a[9] = delivered;
                            a[10] = delivered.plus(Duration.ofDays(2));
                            a[11] = "DELIVERED_PLUS_N";
                            a[16] = 1;
                            return a;
                        }),
                        DUR,
                        NOW))
                .contains(5, 6);
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[0] = "COMPLETED";
                            a[13] = NOW.minus(Duration.ofDays(10));
                            a[10] = NOW.minus(Duration.ofDays(1));
                            a[11] = "PROMISE_PLUS_BUFFER";
                            return a;
                        }),
                        DUR,
                        NOW))
                .doesNotContain(5);
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[0] = "COMPLETED";
                            a[10] = NOW;
                            a[11] = "PROMISE_PLUS_BUFFER";
                            return a;
                        }),
                        DUR,
                        NOW))
                .contains(5);
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[0] = "COMPLETED";
                            a[10] = null;
                            a[11] = "PROMISE_PLUS_BUFFER";
                            return a;
                        }),
                        DUR,
                        NOW))
                .contains(5);
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[0] = "COMPLETED";
                            a[10] = NOW;
                            a[11] = "OPS";
                            a[16] = 2;
                            return a;
                        }),
                        DUR,
                        NOW))
                .isEmpty();
        // 9、11、12
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[17] = true;
                            return a;
                        }),
                        DUR,
                        NOW))
                .containsExactly(9);
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[0] = "WAIT_SHIP";
                            a[19] = List.of(new ConsistencyRules.DeliveryFact(
                                    "PENDING_LABEL", 1, NOW.minus(Duration.ofDays(1))));
                            return a;
                        }),
                        DUR,
                        NOW))
                .containsExactly(11);
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[0] = "WAIT_SHIP";
                            a[15] = true;
                            a[19] = List.of();
                            return a;
                        }),
                        DUR,
                        NOW))
                .isEmpty();
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[0] = "WAIT_SHIP";
                            a[2] = DeliveryBy.SELLER;
                            a[12] = NOW.minus(Duration.ofDays(6));
                            a[19] = List.of();
                            return a;
                        }),
                        DUR,
                        NOW))
                .containsExactly(11);
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[0] = "WAIT_SHIP";
                            a[2] = DeliveryBy.SELLER;
                            a[12] = NOW.minus(Duration.ofDays(2));
                            a[19] = List.of();
                            return a;
                        }),
                        DUR,
                        NOW))
                .isEmpty();
        assertThat(ConsistencyRules.check(
                        with(healthy(), a -> {
                            a[14] = 2;
                            return a;
                        }),
                        DUR,
                        NOW))
                .containsExactly(12);
    }

    static ConsistencyRules.CrossFacts cross(
            List<ConsistencyRules.LineFact> lines,
            List<ConsistencyRules.AftersaleFact> aftersales,
            List<ConsistencyRules.ClearanceFact> clearances,
            ConsistencyRules.PaymentFact payment) {
        return new ConsistencyRules.CrossFacts(lines, aftersales, clearances, payment);
    }

    static ConsistencyRules.Facts withCross(ConsistencyRules.CrossFacts x) {
        return with(healthy(), a -> {
            a[20] = x;
            return a;
        });
    }

    @Test
    void crossModuleCombinationsTwoSevenEightNineTen() {
        // 2：同一行 1 件已未发货仅退款，又有 1 件出库（行 1 件）
        assertThat(ConsistencyRules.check(
                        withCross(cross(
                                List.of(new ConsistencyRules.LineFact(1, d("1"), d("1"), d("1"))),
                                List.of(),
                                List.of(),
                                null)),
                        DUR,
                        NOW))
                .containsExactly(2);
        // 部分出库 + 部分退款不超过行件数：不命中
        assertThat(ConsistencyRules.check(
                        withCross(cross(
                                List.of(new ConsistencyRules.LineFact(1, d("2"), d("1"), d("1"))),
                                List.of(),
                                List.of(),
                                null)),
                        DUR,
                        NOW))
                .isEmpty();
        // 7：清分 SETTLEABLE 且有进行中售后；或拒付中
        ConsistencyRules.AftersaleFact inProgress =
                new ConsistencyRules.AftersaleFact("AS1", "RETURN_REFUND", "WAIT_BUYER_RETURN", null);
        assertThat(ConsistencyRules.check(
                        withCross(cross(
                                List.of(),
                                List.of(inProgress),
                                List.of(new ConsistencyRules.ClearanceFact("SETTLEABLE")),
                                null)),
                        DUR,
                        NOW))
                .containsExactly(7);
        ConsistencyRules.PaymentFact hold = new ConsistencyRules.PaymentFact(d("50.00"), d("0"), d("0"), d("0"), true);
        assertThat(ConsistencyRules.check(
                        withCross(cross(
                                List.of(), List.of(), List.of(new ConsistencyRules.ClearanceFact("SETTLEABLE")), hold)),
                        DUR,
                        NOW))
                .containsExactly(7);
        // 清分 HELD 不命中；一期无清分（空列表）不命中
        assertThat(ConsistencyRules.check(
                        withCross(cross(
                                List.of(),
                                List.of(inProgress),
                                List.of(new ConsistencyRules.ClearanceFact("HELD")),
                                hold)),
                        DUR,
                        NOW))
                .isEmpty();
        assertThat(ConsistencyRules.check(withCross(cross(List.of(), List.of(inProgress), List.of(), hold)), DUR, NOW))
                .isEmpty();
        // 8：商家配送、SETTLEABLE、无签收
        assertThat(ConsistencyRules.check(
                        with(
                                withCross(cross(
                                        List.of(),
                                        List.of(),
                                        List.of(new ConsistencyRules.ClearanceFact("SETTLEABLE")),
                                        null)),
                                a -> {
                                    a[2] = DeliveryBy.SELLER;
                                    return a;
                                }),
                        DUR,
                        NOW))
                .containsExactly(8);
        assertThat(ConsistencyRules.check(
                        with(
                                withCross(cross(
                                        List.of(),
                                        List.of(),
                                        List.of(new ConsistencyRules.ClearanceFact("SETTLEABLE")),
                                        null)),
                                a -> {
                                    a[2] = DeliveryBy.SELLER;
                                    a[9] = NOW.minus(Duration.ofDays(1));
                                    return a;
                                }),
                        DUR,
                        NOW))
                .isEmpty();
        // 9 支付部分：已退 + 退款中 + 拒付扣回 > 实收
        assertThat(ConsistencyRules.check(
                        withCross(cross(
                                List.of(),
                                List.of(),
                                List.of(),
                                new ConsistencyRules.PaymentFact(
                                        d("50.00"), d("30.00"), d("15.00"), d("5.01"), false))),
                        DUR,
                        NOW))
                .containsExactly(9);
        assertThat(ConsistencyRules.check(
                        withCross(cross(
                                List.of(),
                                List.of(),
                                List.of(),
                                new ConsistencyRules.PaymentFact(
                                        d("50.00"), d("30.00"), d("15.00"), d("5.00"), false))),
                        DUR,
                        NOW))
                .isEmpty();
        // 10：售后 REFUNDED 而退款单未成功（或缺失）；线下退款完成不命中
        assertThat(ConsistencyRules.check(
                        withCross(cross(
                                List.of(),
                                List.of(new ConsistencyRules.AftersaleFact(
                                        "AS2", "RETURN_REFUND", "REFUNDED", "PROCESSING")),
                                List.of(),
                                null)),
                        DUR,
                        NOW))
                .containsExactly(10);
        assertThat(ConsistencyRules.check(
                        withCross(cross(
                                List.of(),
                                List.of(new ConsistencyRules.AftersaleFact("AS3", "RETURN_REFUND", "REFUNDED", null)),
                                List.of(),
                                null)),
                        DUR,
                        NOW))
                .containsExactly(10);
        assertThat(ConsistencyRules.check(
                        withCross(cross(
                                List.of(),
                                List.of(new ConsistencyRules.AftersaleFact(
                                        "AS4", "RETURN_REFUND", "REFUNDED", "OFFLINE_DONE")),
                                List.of(),
                                null)),
                        DUR,
                        NOW))
                .isEmpty();
        // 空的跨模块事实（null 列表）按无事实处理
        assertThat(ConsistencyRules.check(withCross(new ConsistencyRules.CrossFacts(null, null, null, null)), DUR, NOW))
                .isEmpty();
        assertThat(ConsistencyRules.check(withCross(null), DUR, NOW)).isEmpty();
    }
}
