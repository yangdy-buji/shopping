package com.yuanyuan.spi.tax;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 一个分组的计算结果。
 *
 * @param calculationId 引擎的计算 id（提交时用）
 * @param lineTax 行键 → 行税额，顺序与引擎返回的一致
 * @param shippingTax 运费税额
 * @param expiresAt 计算的有效期，引擎没给时为 {@code null}
 */
public record TaxCalculation(String calculationId, Map<String, Money> lineTax, Money shippingTax, Instant expiresAt) {

    public TaxCalculation {
        Objects.requireNonNull(calculationId, "calculationId");
        lineTax = lineTax == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(lineTax));
        shippingTax = shippingTax == null ? Money.zero() : shippingTax;
    }
}
