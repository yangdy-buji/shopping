package com.yuanyuan.aftersale.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.ComponentAmount;
import com.yuanyuan.pricing.core.ComponentBalance;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.RefundCalculator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 退款金额四层上限与拆分（设计“退款金额计算与对订单的影响”、专题“价格与金额一致性”§5、§6）：
 *
 * <ol>
 *   <li>按件上限：行实付 × 申请数量 ÷ 行数量，向下取整到分；申请剩余全部件数时取行可退余额（shop-pricing-core RefundCalculator.maxRefundable）
 *   <li>行可退余额：行实付 − 行已退 − 行退款中
 *   <li>子单可退余额：子单实付 − 子单已退 − 退款中（含运费；退运费另受子单运费余额约束）
 *   <li>支付单可退：实收 − 已退 − 退款中（支付服务最终校验，这里只做预检）
 * </ol>
 *
 * 纯函数，无副作用；输入的已退均为“有效已退”（交易退款账本与本模块已成功 / 退款中记录取大，见 {@link #effective}）。
 */
public final class RefundMath {

    public static final String QUANTITY_EXCEEDED = "QUANTITY_EXCEEDED";
    public static final String NEGATIVE_AMOUNT = "NEGATIVE_AMOUNT";
    public static final String EXCEEDS_QUANTITY_CAP = "EXCEEDS_QUANTITY_CAP";
    public static final String EXCEEDS_LINE_BALANCE = "EXCEEDS_LINE_BALANCE";
    public static final String EXCEEDS_FREIGHT_BALANCE = "EXCEEDS_FREIGHT_BALANCE";
    public static final String EXCEEDS_ORDER_BALANCE = "EXCEEDS_ORDER_BALANCE";
    public static final String EXCEEDS_PAYMENT_REFUNDABLE = "EXCEEDS_PAYMENT_REFUNDABLE";

    private RefundMath() {}

    /**
     * 订单行的退款事实。
     *
     * @param refundedQty 有效已退件数（含其他售后单退款中的件数）
     * @param lineRefunded 有效已退金额（含退款中）
     * @param components 行级组件余额（已按有效已退调整）
     */
    public record LineFacts(
            long itemId,
            ItemType itemType,
            Long parentItemId,
            Quantity lineQty,
            Quantity refundedQty,
            Money linePay,
            Money lineRefunded,
            List<ComponentBalance> components) {

        public Quantity remainingQty() {
            Quantity r = lineQty.minus(refundedQty);
            return r.isNegative() ? Quantity.ZERO : r;
        }

        public Money balance() {
            Money b = linePay.minus(lineRefunded);
            return b.isNegative() ? Money.zero(linePay.currency()) : b;
        }
    }

    /**
     * 子单级事实。
     *
     * @param orderRefunded 子单有效已退（含退款中）
     * @param freightComponents 子单级组件余额：FREIGHT、SHIPPING_PROMO、运费税
     * @param paymentRefundable 支付单可退（实收 − 已退），未知为空
     */
    public record OrderFacts(
            Money orderPay, Money orderRefunded, List<ComponentBalance> freightComponents, Money paymentRefundable) {

        public Money orderBalance() {
            Money b = orderPay.minus(orderRefunded);
            return b.isNegative() ? Money.zero(orderPay.currency()) : b;
        }

        public Money freightBalance() {
            Money sum = Money.zero(orderPay.currency());
            for (ComponentBalance c : freightComponents) {
                sum = sum.plus(c.balance());
            }
            return sum.isNegative() ? Money.zero(orderPay.currency()) : sum;
        }
    }

    public record LineRequest(LineFacts facts, Quantity quantity, Money amount) {}

    public record LineResult(
            long itemId,
            Quantity quantity,
            Money maxByQuantity,
            Money lineBalance,
            Money approved,
            List<ComponentAmount> splits,
            String violation) {}

    public record Preview(
            List<LineResult> lines,
            Money approvedTotal,
            Money refundFreight,
            Money freightBalance,
            List<ComponentAmount> freightSplits,
            Money returnLabelFee,
            Money giftDeduction,
            Money refundTotal,
            List<String> orderViolations) {

        public boolean valid() {
            return orderViolations.isEmpty() && lines.stream().allMatch(l -> l.violation() == null);
        }
    }

    /** 第 1 层：按件上限；数量为 0（非按件的协商补偿）时取行可退余额；超过剩余件数时返回 0。 */
    public static Money quantityCap(LineFacts l, Quantity qty) {
        Objects.requireNonNull(qty, "qty");
        if (qty.isZero()) {
            return l.balance();
        }
        if (qty.isNegative() || qty.compareTo(l.remainingQty()) > 0) {
            return Money.zero(l.linePay().currency());
        }
        return RefundCalculator.maxRefundable(l.linePay(), l.balance(), qty, l.remainingQty(), l.lineQty());
    }

    /** 第 1、2 层校验；正常返回 null。 */
    public static String lineViolation(LineFacts l, Quantity qty, Money amount) {
        if (qty.isNegative() || qty.compareTo(l.remainingQty()) > 0) {
            return QUANTITY_EXCEEDED;
        }
        if (amount.isNegative()) {
            return NEGATIVE_AMOUNT;
        }
        if (amount.greaterThan(l.balance())) {
            return EXCEEDS_LINE_BALANCE;
        }
        if (amount.greaterThan(quantityCap(l, qty))) {
            return EXCEEDS_QUANTITY_CAP;
        }
        return null;
    }

    /** 退完该行剩余件数且金额等于行余额时各组件取剩余余额，否则按比例向零取整（RefundCalculator.split）。 */
    public static List<ComponentAmount> splitLine(LineFacts l, Quantity qty, Money amount) {
        if (qty.isZero() && amount.isZero()) {
            return List.of(); // 未退回的赠品：不计入任何组件
        }
        if (l.components().isEmpty()) {
            if (!amount.isZero()) {
                throw new IllegalStateException("line " + l.itemId() + " has no amount components");
            }
            return List.of();
        }
        boolean takeAll =
                qty.isPositive() && qty.compareTo(l.remainingQty()) == 0 && amount.compareTo(l.balance()) == 0;
        return RefundCalculator.split(l.components(), amount, takeAll);
    }

    /** 退运费拆为 FREIGHT / SHIPPING_PROMO / 运费税；等于运费余额时取剩余余额。 */
    public static List<ComponentAmount> splitFreight(OrderFacts o, Money freight) {
        if (freight.isZero() || o.freightComponents().isEmpty()) {
            return List.of();
        }
        return RefundCalculator.split(o.freightComponents(), freight, freight.compareTo(o.freightBalance()) == 0);
    }

    /** 退款总额 = 同意金额 + 退运费 − 面单费 − 赠品扣减，扣至 0 为止（重新上架费二期预留）。 */
    public static Money refundTotal(Money approved, Money freight, Money labelFee, Money giftDeduction) {
        Money net = approved.plus(freight).minus(labelFee).minus(giftDeduction);
        return net.isNegative() ? Money.zero(approved.currency()) : net;
    }

    /** 四层上限的整体试算；超限不抛错，写在 violation / orderViolations。 */
    public static Preview preview(
            List<LineRequest> requests, Money freight, Money labelFee, Money giftDeduction, OrderFacts order) {
        List<LineResult> lines = new ArrayList<>();
        Money approved = Money.zero(order.orderPay().currency());
        for (LineRequest r : requests) {
            LineFacts l = r.facts();
            String v = lineViolation(l, r.quantity(), r.amount());
            List<ComponentAmount> splits = v == null ? splitLine(l, r.quantity(), r.amount()) : List.of();
            lines.add(new LineResult(
                    l.itemId(), r.quantity(), quantityCap(l, r.quantity()), l.balance(), r.amount(), splits, v));
            approved = approved.plus(r.amount());
        }
        List<String> orderViolations = new ArrayList<>();
        List<ComponentAmount> freightSplits = List.of();
        if (freight.isNegative() || freight.greaterThan(order.freightBalance())) {
            orderViolations.add(EXCEEDS_FREIGHT_BALANCE);
        } else {
            freightSplits = splitFreight(order, freight);
        }
        if (approved.plus(freight).greaterThan(order.orderBalance())) {
            orderViolations.add(EXCEEDS_ORDER_BALANCE);
        }
        Money total = refundTotal(approved, freight, labelFee, giftDeduction);
        if (order.paymentRefundable() != null && total.greaterThan(order.paymentRefundable())) {
            orderViolations.add(EXCEEDS_PAYMENT_REFUNDABLE);
        }
        return new Preview(
                List.copyOf(lines),
                approved,
                freight,
                order.freightBalance(),
                freightSplits,
                labelFee,
                giftDeduction,
                total,
                List.copyOf(orderViolations));
    }

    /** 组件键：component + sourceId。 */
    public static String key(AmountComponent component, String sourceId) {
        return component.name() + "|" + (sourceId == null ? "" : sourceId);
    }

    /**
     * 有效已退：交易退款账本（按 AftersaleRefunded 异步写入）可能滞后于本模块，已退取两者较大者，再加上本模块退款中的金额。
     *
     * @param localSucceeded 本模块已退款成功的拆分合计（key 见 {@link #key}）
     * @param localInFlight 本模块退款中（未成功）的拆分合计
     */
    public static List<ComponentBalance> effective(
            List<ComponentBalance> trade, Map<String, Money> localSucceeded, Map<String, Money> localInFlight) {
        List<ComponentBalance> out = new ArrayList<>(trade.size());
        for (ComponentBalance c : trade) {
            String k = key(c.component(), c.sourceId());
            Money refunded = maxAbs(c.refunded(), localSucceeded.get(k));
            Money inflight = localInFlight.get(k);
            if (inflight != null) {
                refunded = refunded.plus(inflight);
            }
            out.add(new ComponentBalance(c.component(), c.sourceId(), c.bearer(), c.original(), refunded, c.purpose()));
        }
        return out;
    }

    /** 组件带符号（优惠为负）：按绝对值取大者。 */
    static Money maxAbs(Money a, Money b) {
        if (b == null) {
            return a;
        }
        return b.amount().abs().compareTo(a.amount().abs()) > 0 ? b : a;
    }

    /** 金额取大者（空视为 0）。 */
    public static Money max(Money a, Money b) {
        if (b == null) {
            return a;
        }
        return a.max(b);
    }
}
