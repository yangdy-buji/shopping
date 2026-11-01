package com.yuanyuan.common;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 数量值对象，库里对应 DECIMAL(18,3)。整数商品 scale = 0，按重量销售的商品最多 3 位小数（为二期预留）。
 */
public record Quantity(BigDecimal value) implements Comparable<Quantity> {

    private static final int MAX_SCALE = 3;
    public static final Quantity ZERO = new Quantity(BigDecimal.ZERO);
    public static final Quantity ONE = new Quantity(BigDecimal.ONE);

    public Quantity {
        Objects.requireNonNull(value, "value");
        value = value.stripTrailingZeros();
        if (value.scale() < 0) {
            value = value.setScale(0);
        }
        if (value.scale() > MAX_SCALE) {
            throw new IllegalArgumentException("quantity scale must be <= 3: " + value);
        }
        if (value.precision() - value.scale() > 15) {
            throw new IllegalArgumentException("quantity exceeds DECIMAL(18,3)");
        }
    }

    public static Quantity of(long value) {
        return new Quantity(BigDecimal.valueOf(value));
    }

    public static Quantity of(String value) {
        return new Quantity(new BigDecimal(value));
    }

    public Quantity plus(Quantity other) {
        return new Quantity(value.add(other.value));
    }

    public Quantity minus(Quantity other) {
        return new Quantity(value.subtract(other.value));
    }

    public boolean isWhole() {
        return value.scale() == 0;
    }

    public boolean isPositive() {
        return value.signum() > 0;
    }

    public boolean isNegative() {
        return value.signum() < 0;
    }

    public boolean isZero() {
        return value.signum() == 0;
    }

    /** 整数数量；有小数时抛异常。 */
    public long longValueExact() {
        return value.longValueExact();
    }

    @Override
    public int compareTo(Quantity other) {
        return value.compareTo(other.value);
    }

    @Override
    public String toString() {
        return value.toPlainString();
    }
}
