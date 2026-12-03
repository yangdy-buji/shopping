package com.yuanyuan.common.model;

import com.yuanyuan.common.Money;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;

/**
 * 银行卡单笔最低扣款（变更 iteration-5 #782）：Stripe 美元卡支付最低 $0.50（Apple Pay / Google Pay 是卡的形态，同一下限）。
 * 应付 $0.01–$0.49 时卡不可用、只走 PayPal（支付守卫与路由）；设价低于 $0.50 给不拦截的提示（商品价格）。两处共用这里的常量。
 *
 * <p>按币种（中国站 cn-#7、cn-#29）：下限按金额自己的币种查 {@link #TABLE}，表里没有的币种不设卡类下限（中国站没有银行卡直付，
 * 微信支付、支付宝的最低额 0.01 元由支付路由规则 {@code provider_route.conditions.minAmount} 按币种、方式配置）。
 */
public final class CardMinimum {

    /** 卡支付最低应付金额（USD）。 */
    public static final Money USD = Money.of("0.50", Money.USD);

    /** 各币种的卡支付下限；加币种时在这里加一行。 */
    static final Map<Currency, Money> TABLE = Map.of(Money.USD, USD);

    private CardMinimum() {}

    /** 该币种的卡支付下限；没有下限时为空。 */
    public static Optional<Money> of(Currency currency) {
        return Optional.ofNullable(currency == null ? null : TABLE.get(currency));
    }

    /** 金额为正且低于其币种的卡支付下限（0 元单不走渠道，不在此列；没有下限的币种恒为 false）。 */
    public static boolean below(Money amount) {
        if (amount == null || !amount.isPositive()) {
            return false;
        }
        Money min = TABLE.get(amount.currency());
        return min != null && amount.lessThan(min);
    }
}
