package com.yuanyuan.web.seller;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;

/** 商家后台的金额；金额用字符串收发，币种只能是本站币种。 */
record SellerMoneyJson(String amount, String currency) {

    static SellerMoneyJson of(Money m) {
        return m == null ? null : new SellerMoneyJson(m.amount().toPlainString(), SiteContext.currencyCode());
    }

    static Money toMoney(SellerMoneyJson m) {
        if (m == null || m.amount() == null || m.amount().isBlank()) {
            return null;
        }
        if (m.currency() != null
                && !m.currency().isBlank()
                && !SiteContext.currencyCode().equals(m.currency())) {
            throw SellerArguments.invalid();
        }
        try {
            return Money.of(m.amount().strip(), SiteContext.currency());
        } catch (RuntimeException e) {
            throw SellerArguments.invalid();
        }
    }
}
