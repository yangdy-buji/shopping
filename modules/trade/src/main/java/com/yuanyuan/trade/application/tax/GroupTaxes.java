package com.yuanyuan.trade.application.tax;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.Map;

/**
 * 税务引擎按子单返回的 {@link TaxProvider.GroupTax} 的金额汇总（税务补算与改地址重算共用同一口径）：
 * 税 = 运费税 + 各行税；州规定费用（如 CO 零售配送费）单列，不计入税。
 */
public final class GroupTaxes {

    private GroupTaxes() {}

    /** 子单税额 = 运费税 + 各行税；g 为空（引擎未返回该子单）按 0。 */
    public static BigDecimal tax(TaxProvider.GroupTax g) {
        if (g == null) {
            return BigDecimal.ZERO;
        }
        BigDecimal v = g.freightTax() == null ? BigDecimal.ZERO : g.freightTax().amount();
        return v.add(sum(g.taxByLine()));
    }

    /** 子单州规定费用之和；g 为空按 0。 */
    public static BigDecimal fee(TaxProvider.GroupTax g) {
        return g == null ? BigDecimal.ZERO : sum(g.regulatoryFees());
    }

    private static BigDecimal sum(Map<String, Money> amounts) {
        BigDecimal v = BigDecimal.ZERO;
        if (amounts != null) {
            for (Money m : amounts.values()) {
                v = v.add(m.amount());
            }
        }
        return v;
    }
}
