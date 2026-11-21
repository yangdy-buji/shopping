package com.yuanyuan.agent.application.tools;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.math.BigDecimal;

/** 读工具输出的公共小件（平台 SPI 计划 N3）：金额输出为字符串（不让模型对浮点做运算）+ 币种。 */
final class ToolViews {

    private ToolViews() {}

    /** @param value 两位小数的字符串，如 {@code 25.98} */
    record Amount(String value, String currency) {}

    static Amount amount(Money m) {
        return m == null
                ? null
                : new Amount(
                        m.amount().setScale(2, java.math.RoundingMode.HALF_UP).toPlainString(),
                        m.currency().getCurrencyCode());
    }

    static String quantity(Quantity q) {
        return q == null ? null : q.value().stripTrailingZeros().toPlainString();
    }

    static String decimal(BigDecimal d) {
        return d == null ? null : d.stripTrailingZeros().toPlainString();
    }

    static String zip3(String zip) {
        if (zip == null) {
            return null;
        }
        String digits = zip.strip();
        return digits.length() >= 3 ? digits.substring(0, 3) : null;
    }

    static int size(Integer requested, int fallback, int max) {
        if (requested == null || requested < 1) {
            return fallback;
        }
        return Math.min(requested, max);
    }

    static int page(Integer requested) {
        return requested == null || requested < 1 ? 1 : requested;
    }
}
