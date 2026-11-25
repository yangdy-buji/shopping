package com.yuanyuan.b2b.domain;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collection;
import java.util.Currency;

/**
 * 报价金额：单价最多 4 位小数（外贸单价常有 0.085 这样的），行小计 = 单价 × 数量，HALF_UP 到 2 位；总计 = 各行小计之和。
 */
public final class QuoteMath {

    /** 单价小数位（DECIMAL(18,4)）。 */
    public static final int PRICE_SCALE = 4;

    public static final long MAX_QUANTITY = 1_000_000_000L;
    /** 单价上限：乘上数量上限也不超过 DECIMAL(18,2)。 */
    public static final BigDecimal MAX_UNIT_PRICE = new BigDecimal("1000000");

    private QuoteMath() {}

    public static boolean validQuantity(long quantity) {
        return quantity >= 1 && quantity <= MAX_QUANTITY;
    }

    /** 不做舍入：多于 4 位小数直接不收。 */
    public static boolean validUnitPrice(BigDecimal price) {
        return price != null
                && price.signum() >= 0
                && price.compareTo(MAX_UNIT_PRICE) <= 0
                && price.stripTrailingZeros().scale() <= PRICE_SCALE;
    }

    public static Money lineTotal(BigDecimal unitPrice, long quantity, Currency currency) {
        return Money.of(unitPrice.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP), currency);
    }

    public static Money total(Collection<Money> lines, Currency currency) {
        Money sum = Money.zero(currency);
        for (Money m : lines) {
            sum = sum.plus(m);
        }
        return sum;
    }
}
