package com.yuanyuan.web.admin.price;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.PriceError;
import java.math.BigDecimal;
import java.util.regex.Pattern;

/**
 * 金额 JSON（API 与鉴权规范 §2）：{"amount":"19.99","currency":"USD"}，amount 为字符串。
 * 入参严格校验：最多 2 位小数（不静默舍入）、一期只收 USD。
 */
public record PriceMoney(String amount, String currency) {

    private static final Pattern AMOUNT = Pattern.compile("^-?\\d{1,16}(\\.\\d{1,2})?$");

    public static PriceMoney of(Money m) {
        return m == null ? null : new PriceMoney(m.toPlainString(), m.currency().getCurrencyCode());
    }

    /** 空对象返回 null；格式不合法抛 PRICE_INVALID_AMOUNT。 */
    static Money parse(PriceMoney m) {
        if (m == null || m.amount() == null || m.amount().isBlank()) {
            return null;
        }
        String a = m.amount().trim();
        if (!AMOUNT.matcher(a).matches()
                || m.currency() != null
                        && !m.currency().isBlank()
                        && !SiteContext.currencyCode().equals(m.currency())) {
            throw new BizException(PriceError.PRICE_INVALID_AMOUNT);
        }
        return Money.of(new BigDecimal(a), SiteContext.currency());
    }

    static Money required(PriceMoney m) {
        Money v = parse(m);
        if (v == null) {
            throw new BizException(PriceError.PRICE_INVALID_AMOUNT);
        }
        return v;
    }
}
