package com.yuanyuan.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.Viewer;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 迭代 3 切片 4 的纯函数：改地址差额、可执行操作（付款后取消、改地址、运营动作）、钱货互锁禁止组合。 */
class Iteration3DomainTest {

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    // ---------------------------------------------------------------- 改地址差额

    @Test
    void addressChangeLowerTaxAndFreightRefundsBoth() {
        AddressChangeMath.Amounts before = new AddressChangeMath.Amounts(d("8.00"), d("0"), d("6.40"), d("0.28"));
        AddressChangeMath.Diff diff = AddressChangeMath.diff(before, d("6.00"), d("4.10"), d("0"));
        assertThat(diff.increased()).isFalse();
        assertThat(diff.freightDiff()).isEqualByComparingTo("-2.00");
        assertThat(diff.taxDiff()).isEqualByComparingTo("-2.58");
        assertThat(diff.refund()).isEqualByComparingTo("4.58");
        assertThat(diff.freightRefund()).isEqualByComparingTo("2.00");
        assertThat(diff.promoRefund()).isEqualByComparingTo("0");
        assertThat(diff.taxRefund()).isEqualByComparingTo("2.30");
        assertThat(diff.feeRefund()).isEqualByComparingTo("0.28");
        assertThat(diff.freightRefund()
                        .add(diff.promoRefund())
                        .add(diff.taxRefund())
                        .add(diff.feeRefund()))
                .isEqualByComparingTo(diff.refund());
    }

    @Test
    void addressChangeIncreaseIsRejected() {
        AddressChangeMath.Amounts before = new AddressChangeMath.Amounts(d("5.00"), d("0"), d("1.00"), d("0"));
        AddressChangeMath.Diff diff = AddressChangeMath.diff(before, d("9.00"), d("1.00"), d("0"));
        assertThat(diff.increased()).isTrue();
        assertThat(diff.refund()).isEqualByComparingTo("0");
    }

    @Test
    void shippingPromoNeverExceedsNewFreight() {
        // 满额包邮：原运费 10 全免；新运费 6 → 优惠也只剩 6，运费净额不变，不退运费
        AddressChangeMath.Amounts before = new AddressChangeMath.Amounts(d("10.00"), d("-10.00"), d("2.00"), d("0"));
        AddressChangeMath.Diff diff = AddressChangeMath.diff(before, d("6.00"), d("1.50"), d("0"));
        assertThat(diff.after().shippingPromo()).isEqualByComparingTo("-6.00");
        assertThat(diff.freightDiff()).isEqualByComparingTo("0");
        assertThat(diff.refund()).isEqualByComparingTo("0.50");
        assertThat(diff.freightRefund()).isEqualByComparingTo("0");
        assertThat(diff.taxRefund()).isEqualByComparingTo("0.50");
        // 部分优惠：原运费 10、优惠 −4（净 6）；新运费 3 → 优惠 −3（净 0），退净额 6 = FREIGHT 7 + SHIPPING_PROMO −1
        AddressChangeMath.Diff partial = AddressChangeMath.diff(
                new AddressChangeMath.Amounts(d("10.00"), d("-4.00"), d("0"), d("0")), d("3.00"), d("0"), d("0"));
        assertThat(partial.refund()).isEqualByComparingTo("6.00");
        assertThat(partial.promoRefund()).isEqualByComparingTo("-1.00");
        assertThat(partial.freightRefund()).isEqualByComparingTo("7.00");
        assertThat(partial.before().total()).isEqualByComparingTo("6.00");
    }

    @Test
    void componentIncreaseIsNettedAgainstDecreases() {
        // 运费 +1、税 −3：合计 −2 → 只退税 2（退款账本只记减少）
        AddressChangeMath.Amounts before = new AddressChangeMath.Amounts(d("5.00"), d("0"), d("4.00"), d("0"));
        AddressChangeMath.Diff diff = AddressChangeMath.diff(before, d("6.00"), d("1.00"), d("0"));
        assertThat(diff.refund()).isEqualByComparingTo("2.00");
        assertThat(diff.freightRefund()).isEqualByComparingTo("0");
        assertThat(diff.taxRefund()).isEqualByComparingTo("2.00");
    }

    // ---------------------------------------------------------------- 可执行操作

    static OrderActionPolicyFacts facts(OrderStatus status) {
        return new OrderActionPolicyFacts(status);
    }

    /** 小工具：链式构造 OrderFacts。 */
    static final class OrderActionPolicyFacts {
        OrderStatus status;
        int changes;
        boolean outbound;
        boolean held;
        boolean aftersale;
        String type = "PHYSICAL";

        OrderActionPolicyFacts(OrderStatus status) {
            this.status = status;
        }

        DefaultOrderActionPolicy.OrderFacts build() {
            return new DefaultOrderActionPolicy.OrderFacts(
                    type, status, Instant.parse("2026-12-01T00:15:00Z"), changes, 1, outbound, null, held, aftersale);
        }
    }

    static ActionView eval(String code, OrderActionPolicyFacts f, Viewer v) {
        return new DefaultOrderActionPolicy(() -> 2)
                .evaluate(code, DefaultOrderActionPolicy.context(f.build()), v, Instant.parse("2026-12-01T00:00:00Z"));
    }

    @Test
    void cancelAfterPayAndModifyAddress() {
        OrderActionPolicyFacts f = facts(OrderStatus.WAIT_SHIP);
        assertThat(eval(OrderActionCodes.CANCEL_AFTER_PAY, f, Viewer.BUYER).enabled())
                .isTrue();
        assertThat(eval(OrderActionCodes.MODIFY_ADDRESS, f, Viewer.BUYER).enabled())
                .isTrue();
        assertThat(eval(OrderActionCodes.CANCEL_BY_OPS, f, Viewer.OPS).enabled())
                .isTrue();
        assertThat(eval(OrderActionCodes.CANCEL_BY_OPS, f, Viewer.BUYER).enabled())
                .isFalse();
        f.outbound = true;
        assertThat(eval(OrderActionCodes.CANCEL_AFTER_PAY, f, Viewer.BUYER).reason())
                .contains("shipped");
        assertThat(eval(OrderActionCodes.MODIFY_ADDRESS, f, Viewer.BUYER).reason())
                .contains("carrier");
        f.outbound = false;
        f.aftersale = true;
        assertThat(eval(OrderActionCodes.CANCEL_AFTER_PAY, f, Viewer.BUYER).reason())
                .contains("in progress");
        assertThat(eval(OrderActionCodes.MODIFY_ADDRESS, f, Viewer.OPS).enabled())
                .isFalse();
        f.aftersale = false;
        f.changes = 2;
        assertThat(eval(OrderActionCodes.MODIFY_ADDRESS, f, Viewer.BUYER).reason())
                .contains("twice");
        f.changes = 0;
        f.type = "VOUCHER";
        assertThat(eval(OrderActionCodes.MODIFY_ADDRESS, f, Viewer.BUYER).enabled())
                .isFalse();
        assertThat(eval(OrderActionCodes.CANCEL_AFTER_PAY, facts(OrderStatus.SHIPPED), Viewer.BUYER)
                        .enabled())
                .isFalse();
        // 状态不对时白名单内但事实不允许
        DefaultOrderActionPolicy policy = new DefaultOrderActionPolicy();
        var shippedCtx =
                DefaultOrderActionPolicy.context(facts(OrderStatus.SHIPPED).build());
        assertThat(policy.evaluate(OrderActionCodes.MODIFY_ADDRESS, shippedCtx, Viewer.BUYER, Instant.EPOCH)
                        .enabled())
                .isFalse();
    }

    @Test
    void opsActionsByStatus() {
        assertThat(eval(OrderActionCodes.FORCE_CLOSE, facts(OrderStatus.WAIT_PAY), Viewer.OPS)
                        .enabled())
                .isTrue();
        assertThat(eval(OrderActionCodes.FORCE_CLOSE, facts(OrderStatus.WAIT_SHIP), Viewer.OPS)
                        .enabled())
                .isFalse();
        OrderActionPolicyFacts shipped = facts(OrderStatus.SHIPPED);
        assertThat(eval(OrderActionCodes.COMPLETE_BY_OPS, shipped, Viewer.OPS).enabled())
                .isTrue();
        assertThat(eval(OrderActionCodes.POSTPONE_COMPLETION, shipped, Viewer.OPS)
                        .enabled())
                .isTrue();
        shipped.held = true;
        assertThat(eval(OrderActionCodes.COMPLETE_BY_OPS, shipped, Viewer.OPS).reason())
                .contains("on hold");
        assertThat(new DefaultOrderActionPolicy()
                                .compute(
                                        DefaultOrderActionPolicy.context(
                                                facts(OrderStatus.SHIPPED).build()),
                                        Viewer.OPS,
                                        Instant.EPOCH)
                                .stream()
                                .map(ActionView::code))
                .containsExactly(OrderActionCodes.COMPLETE_BY_OPS, OrderActionCodes.POSTPONE_COMPLETION);
        // 非 SHIPPED 时这两个动作即使被评估也不可用
        DefaultOrderActionPolicy policy = new DefaultOrderActionPolicy();
        var ctx = new com.yuanyuan.trade.api.OrderActionPolicy.OrderActionContext(
                OrderStatus.COMPLETED,
                BuiltinFlow.FLOW_CODE,
                "COMPLETED",
                java.util.Map.of(
                        Viewer.OPS,
                        java.util.Set.of(OrderActionCodes.COMPLETE_BY_OPS, OrderActionCodes.POSTPONE_COMPLETION, "X")),
                "PHYSICAL",
                0,
                1,
                false,
                false,
                null,
                null,
                false,
                null,
                false,
                false,
                List.of());
        assertThat(policy.evaluate(OrderActionCodes.COMPLETE_BY_OPS, ctx, Viewer.OPS, Instant.EPOCH)
                        .enabled())
                .isFalse();
        assertThat(policy.evaluate(OrderActionCodes.POSTPONE_COMPLETION, ctx, Viewer.OPS, Instant.EPOCH)
                        .enabled())
                .isFalse();
        assertThat(policy.evaluate("X", ctx, Viewer.OPS, Instant.EPOCH).enabled())
                .isFalse();
    }

    @Test
    void disputeHoldBlocksCancelAndAddress() {
        DefaultOrderActionPolicy policy = new DefaultOrderActionPolicy();
        var ctx = new com.yuanyuan.trade.api.OrderActionPolicy.OrderActionContext(
                OrderStatus.WAIT_SHIP,
                BuiltinFlow.FLOW_CODE,
                "WAIT_SHIP",
                BuiltinFlow.stageActions(OrderStatus.WAIT_SHIP),
                "PHYSICAL",
                0,
                1,
                true,
                false,
                null,
                null,
                false,
                null,
                false,
                false,
                List.of());
        assertThat(policy.evaluate(OrderActionCodes.CANCEL_AFTER_PAY, ctx, Viewer.BUYER, Instant.EPOCH)
                        .reason())
                .contains("dispute");
        assertThat(policy.evaluate(OrderActionCodes.MODIFY_ADDRESS, ctx, Viewer.BUYER, Instant.EPOCH)
                        .reason())
                .contains("dispute");
    }

    // ---------------------------------------------------------------- 禁止组合

    static final ConsistencyRules.Durations DUR = new ConsistencyRules.Durations(
            Duration.ofDays(7), Duration.ofDays(7), Duration.ofDays(10), Duration.ofDays(5));
    static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");

    static ConsistencyRules.Facts healthy() {
        return new ConsistencyRules.Facts(
                "SHIPPED",
                "PAID",
                "PLATFORM",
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
                List.of(new ConsistencyRules.DeliveryFact("SHIPPED", 1, null)));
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
            f.deliveries()
        };
        a = change.apply(a);
        @SuppressWarnings("unchecked")
        List<ConsistencyRules.DeliveryFact> ds = (List<ConsistencyRules.DeliveryFact>) a[19];
        return new ConsistencyRules.Facts(
                (String) a[0],
                (String) a[1],
                (String) a[2],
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
                ds);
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
                            a[2] = "SELLER";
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
                            a[2] = "SELLER";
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
}
