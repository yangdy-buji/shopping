package com.yuanyuan.common.model;

import com.yuanyuan.common.Money;

/**
 * 银行卡单笔最低扣款（变更 iteration-5 #782）：Stripe 美元卡支付最低 $0.50（Apple Pay / Google Pay 是卡的形态，同一下限）。
 * 应付 $0.01–$0.49 时卡不可用、只走 PayPal（支付守卫与路由）；设价低于 $0.50 给不拦截的提示（商品价格）。两处共用这里的常量。
 */
public final class CardMinimum {

    /** 卡支付最低应付金额（USD）。 */
    public static final Money USD = Money.of("0.50", Money.USD);

    private CardMinimum() {}

    /** 金额为正且低于卡支付下限（0 元单不走渠道，不在此列）。 */
    public static boolean below(Money amount) {
        return amount != null && amount.isPositive() && Money.USD.equals(amount.currency()) && amount.lessThan(USD);
    }
}
