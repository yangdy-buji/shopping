package com.yuanyuan.common;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;
import java.util.Objects;

/**
 * 金额值对象。库里对应 DECIMAL(18,2) + currency CHAR(3)；禁止用 double 表示金额。
 *
 * <p>构造时按币种精度 HALF_UP 舍入。分摊、可退上限、退款拆分不要用 {@link #times} 自行舍入，统一走 shop-pricing-core（见总纲 §11
 * “金额分摊与尾差”）。
 *
 * <p>币种（中国站设计 §5.1，变更 cn-#1）：接受任何两位小数的 ISO 4217 币种（USD、CNY…）；零位或三位小数的币种先拒绝，用到时再放开。
 * 加减、比较两边币种不同时抛 {@link IllegalArgumentException}。新代码不要用 {@link #usd} 与无参 {@link #zero()}：本站点的币种取
 * {@link com.yuanyuan.common.site.SiteContext#currency()}，已有金额沿用它自己的币种（semgrep 规则 {@code money-explicit-currency}
 * 按目录禁止）。
 */
public record Money(BigDecimal amount, Currency currency) implements Comparable<Money> {

    public static final Currency USD = Currency.getInstance("USD");
    /** DECIMAL(18,2) 的整数部分最多 16 位。 */
    private static final int MAX_PRECISION = 18;

    public Money {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(currency, "currency");
        if (!supported(currency)) {
            throw new IllegalArgumentException("unsupported currency: " + currency);
        }
        amount = amount.setScale(currency.getDefaultFractionDigits(), RoundingMode.HALF_UP);
        if (amount.precision() > MAX_PRECISION) {
            throw new IllegalArgumentException("amount exceeds DECIMAL(18,2)");
        }
    }

    public static Money of(BigDecimal amount, Currency currency) {
        return new Money(amount, currency);
    }

    public static Money of(String amount, Currency currency) {
        return new Money(new BigDecimal(amount), currency);
    }

    /** 是否支持该币种：库里金额列是 DECIMAL(18,2)，只接受两位小数的币种。 */
    public static boolean supported(Currency currency) {
        return currency != null && currency.getDefaultFractionDigits() == 2;
    }

    /** 美元金额；新代码用 {@code Money.of(x, SiteContext.currency())}（cn-#1）。 */
    public static Money usd(String amount) {
        return new Money(new BigDecimal(amount), USD);
    }

    /** 美元金额；新代码用 {@code Money.of(x, SiteContext.currency())}（cn-#1）。 */
    public static Money usd(BigDecimal amount) {
        return new Money(amount, USD);
    }

    /** 美元零；新代码用 {@code Money.zero(currency)}（cn-#1）。 */
    public static Money zero() {
        return zero(USD);
    }

    public static Money zero(Currency currency) {
        return new Money(BigDecimal.ZERO, currency);
    }

    public Money plus(Money other) {
        check(other);
        return new Money(amount.add(other.amount), currency);
    }

    public Money minus(Money other) {
        check(other);
        return new Money(amount.subtract(other.amount), currency);
    }

    /** 乘以系数并按币种精度 HALF_UP 舍入。仅用于单价 × 数量等不涉及分摊的场景。 */
    public Money times(BigDecimal factor) {
        return new Money(amount.multiply(factor), currency);
    }

    public Money times(long factor) {
        return times(BigDecimal.valueOf(factor));
    }

    public Money negate() {
        return new Money(amount.negate(), currency);
    }

    public boolean isZero() {
        return amount.signum() == 0;
    }

    public boolean isPositive() {
        return amount.signum() > 0;
    }

    public boolean isNegative() {
        return amount.signum() < 0;
    }

    public boolean greaterThan(Money other) {
        return compareTo(other) > 0;
    }

    public boolean lessThan(Money other) {
        return compareTo(other) < 0;
    }

    public Money min(Money other) {
        return compareTo(other) <= 0 ? this : other;
    }

    public Money max(Money other) {
        return compareTo(other) >= 0 ? this : other;
    }

    @Override
    public int compareTo(Money other) {
        check(other);
        return amount.compareTo(other.amount);
    }

    /** 接口层金额字符串，如 "19.99"（API 规范 §2：amount 为字符串）。 */
    public String toPlainString() {
        return amount.toPlainString();
    }

    @Override
    public String toString() {
        return amount.toPlainString() + " " + currency.getCurrencyCode();
    }

    private void check(Money other) {
        Objects.requireNonNull(other, "other");
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException("currency mismatch: " + currency + " vs " + other.currency);
        }
    }
}
