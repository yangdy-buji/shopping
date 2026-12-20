package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 可退上限与退款拆分（专题“价格与金额一致性”§5、§6.1）。售后与交易共用；迭代 2 切片 2 按设计 §6.1 实现，售后（迭代 3）接入。
 */
public final class RefundCalculator {

    private static final int RATIO_SCALE = 10;

    private RefundCalculator() {}

    /**
     * 按件上限：申请剩余全部数量时取行可退余额，否则 行实付 × 申请数量 ÷ 行数量 向下取整到分，再被余额兜住。
     *
     * @throws IllegalArgumentException 行数量不为正、申请数量不为正或超过剩余数量
     */
    public static Money maxRefundable(
            Money linePay, Money lineBalance, Quantity apply, Quantity remainingQty, Quantity lineQty) {
        Objects.requireNonNull(linePay, "linePay");
        Objects.requireNonNull(lineBalance, "lineBalance");
        if (!lineQty.isPositive()) {
            throw new IllegalArgumentException("lineQty must be positive");
        }
        if (!apply.isPositive() || apply.compareTo(remainingQty) > 0) {
            throw new IllegalArgumentException("apply quantity must be in (0, remaining]");
        }
        if (apply.compareTo(remainingQty) == 0) {
            return lineBalance;
        }
        Money byQty = new Money(
                linePay.amount().multiply(apply.value()).divide(lineQty.value(), 2, RoundingMode.DOWN),
                linePay.currency());
        return byQty.min(lineBalance);
    }

    /**
     * 把一行的同意金额拆回各组件：takeAll（退完该行余额）或同意金额等于行余额时各组件取剩余余额；部分退按比例向零取整到分，
     * 差额计入 ITEM_PRICE（ITEM_PRICE 余额不足时依次计入 FREIGHT、TAX；退运费的组件里没有 ITEM_PRICE，差额先由运费本身吸收，
     * 不挤进运费税）。结果与 balances 顺序一致，之和恒等于 approved。
     *
     * @throws IllegalArgumentException approved 为负或超过行余额、部分退时行余额不为正
     * @throws IllegalStateException 差额无法被 ITEM_PRICE、FREIGHT 与 TAX 吸收（组件余额数据异常）
     */
    public static List<ComponentAmount> split(List<ComponentBalance> balances, Money approved, boolean takeAll) {
        Objects.requireNonNull(balances, "balances");
        Objects.requireNonNull(approved, "approved");
        Money lineBalance = Money.zero(approved.currency());
        for (ComponentBalance b : balances) {
            lineBalance = lineBalance.plus(b.balance());
        }
        if (takeAll || approved.compareTo(lineBalance) == 0) {
            return balances.stream()
                    .map(b -> new ComponentAmount(b.component(), b.sourceId(), b.bearer(), b.balance(), b.purpose()))
                    .toList();
        }
        if (approved.isNegative() || approved.greaterThan(lineBalance)) {
            throw new IllegalArgumentException("approved must be in [0, line balance]");
        }
        BigDecimal ratio = approved.amount().divide(lineBalance.amount(), RATIO_SCALE, RoundingMode.DOWN);
        List<ComponentAmount> parts = new ArrayList<>(balances.size());
        Money sum = Money.zero(approved.currency());
        for (ComponentBalance b : balances) {
            // RoundingMode.DOWN 即向零取整：正数向下、负数（优惠）向上
            BigDecimal v = b.balance().amount().multiply(ratio).setScale(2, RoundingMode.DOWN);
            Money part = new Money(v, approved.currency());
            parts.add(new ComponentAmount(b.component(), b.sourceId(), b.bearer(), part, b.purpose()));
            sum = sum.plus(part);
        }
        Money diff = approved.minus(sum);
        if (!diff.isZero()) {
            diff = absorb(parts, balances, AmountComponent.ITEM_PRICE, diff);
            diff = absorb(parts, balances, AmountComponent.FREIGHT, diff);
            diff = absorb(parts, balances, AmountComponent.TAX, diff);
            if (!diff.isZero()) {
                throw new IllegalStateException("refund split difference cannot be absorbed: " + diff);
            }
        }
        return List.copyOf(parts);
    }

    /** 把差额计入指定组件，使其不超出 [0, 余额]；返回仍未吸收的差额。 */
    private static Money absorb(
            List<ComponentAmount> parts, List<ComponentBalance> balances, AmountComponent component, Money diff) {
        for (int i = 0; i < parts.size() && !diff.isZero(); i++) {
            ComponentAmount p = parts.get(i);
            if (p.component() != component) {
                continue;
            }
            Money balance = balances.get(i).balance();
            Money zero = Money.zero(balance.currency());
            Money target = p.amount().plus(diff).min(balance.max(zero)).max(zero);
            Money taken = target.minus(p.amount());
            parts.set(i, new ComponentAmount(p.component(), p.sourceId(), p.bearer(), target, p.purpose()));
            diff = diff.minus(taken);
        }
        return diff;
    }
}
