package com.yuanyuan.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.Viewer;
import java.math.BigDecimal;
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
        FulfillmentType type = FulfillmentType.PHYSICAL;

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
        // 上限可热调：文案随配置（review 修复，原先固定写 twice）
        var threeTimes = new DefaultOrderActionPolicy(() -> 3);
        f.changes = 3;
        assertThat(threeTimes
                        .evaluate(
                                OrderActionCodes.MODIFY_ADDRESS,
                                DefaultOrderActionPolicy.context(f.build()),
                                Viewer.BUYER,
                                Instant.parse("2026-12-01T00:00:00Z"))
                        .reason())
                .isEqualTo("The shipping address can only be changed 3 times per order.");
        assertThat(com.yuanyuan.common.i18n.DefaultMessages.find(DefaultOrderActionPolicy.addressLimitReason(1))
                        .orElseThrow())
                .isEqualTo("The shipping address can only be changed once per order.");
        f.changes = 0;
        f.type = FulfillmentType.VOUCHER;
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
                FulfillmentType.PHYSICAL,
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
                List.of(),
                null);
        assertThat(policy.evaluate(OrderActionCodes.COMPLETE_BY_OPS, ctx, Viewer.OPS, Instant.EPOCH)
                        .enabled())
                .isFalse();
        assertThat(policy.evaluate(OrderActionCodes.POSTPONE_COMPLETION, ctx, Viewer.OPS, Instant.EPOCH)
                        .enabled())
                .isFalse();
        assertThat(policy.evaluate("X", ctx, Viewer.OPS, Instant.EPOCH).enabled())
                .isFalse();
    }

    /** 即时配送按距离收费、门店可能已叫了骑手：谁都不能改地址，其余同快递（cn-#170）。 */
    @Test
    void instantOrdersKeepEverythingExceptTheAddressChange() {
        var facts = new DefaultOrderActionPolicy.OrderFacts(
                FulfillmentType.PHYSICAL, OrderStatus.WAIT_SHIP, null, 0, 1, false, null, false, false);
        var express = DefaultOrderActionPolicy.context(facts, List.of(), false, null);
        var instant = DefaultOrderActionPolicy.context(facts, List.of(), false, null, true);
        for (Viewer v : List.of(Viewer.BUYER, Viewer.OPS)) {
            assertThat(express.stageActions().get(v)).contains(OrderActionCodes.MODIFY_ADDRESS);
            var left = new java.util.HashSet<>(express.stageActions().get(v));
            left.remove(OrderActionCodes.MODIFY_ADDRESS);
            assertThat(instant.stageActions().get(v)).isEqualTo(left);
        }
    }

    /** 自提截单、逾期只限买家自己取消，客服仍可代为取消（cn-#148）。 */
    @Test
    void pickupLockStopsOnlyTheBuyerFromCancelling() {
        DefaultOrderActionPolicy policy = new DefaultOrderActionPolicy();
        var facts = new DefaultOrderActionPolicy.OrderFacts(
                FulfillmentType.PHYSICAL, OrderStatus.WAIT_SHIP, null, 0, 1, false, null, false, false);
        for (String lock : List.of("CUTOFF", "OVERDUE")) {
            var ctx = DefaultOrderActionPolicy.context(facts, List.of(), true, lock);
            var buyer = policy.evaluate(OrderActionCodes.CANCEL_AFTER_PAY, ctx, Viewer.BUYER, Instant.EPOCH);
            assertThat(buyer.enabled()).isFalse();
            assertThat(buyer.reasonText().key()).endsWith(lock.equals("CUTOFF") ? ".pickupCutoff" : ".pickupOverdue");
            assertThat(policy.evaluate(OrderActionCodes.CANCEL_BY_OPS, ctx, Viewer.OPS, Instant.EPOCH)
                            .enabled())
                    .isTrue();
        }
        assertThat(policy.evaluate(
                                OrderActionCodes.CANCEL_AFTER_PAY,
                                DefaultOrderActionPolicy.context(facts, List.of(), true, null),
                                Viewer.BUYER,
                                Instant.EPOCH)
                        .enabled())
                .isTrue();
    }

    @Test
    void disputeHoldBlocksCancelAndAddress() {
        DefaultOrderActionPolicy policy = new DefaultOrderActionPolicy();
        var ctx = new com.yuanyuan.trade.api.OrderActionPolicy.OrderActionContext(
                OrderStatus.WAIT_SHIP,
                BuiltinFlow.FLOW_CODE,
                "WAIT_SHIP",
                BuiltinFlow.stageActions(OrderStatus.WAIT_SHIP),
                FulfillmentType.PHYSICAL,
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
                List.of(),
                null);
        assertThat(policy.evaluate(OrderActionCodes.CANCEL_AFTER_PAY, ctx, Viewer.BUYER, Instant.EPOCH)
                        .reason())
                .contains("dispute");
        assertThat(policy.evaluate(OrderActionCodes.MODIFY_ADDRESS, ctx, Viewer.BUYER, Instant.EPOCH)
                        .reason())
                .contains("dispute");
    }
}
