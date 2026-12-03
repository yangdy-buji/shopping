package com.yuanyuan.spi.invoice;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.Objects;

/**
 * 发票行（含税）。金额为该行实收的含税金额（已扣优惠），税额是平台按价内含税拆出的（C3-4a 订单行 {@code included_tax_amount}），包照传，不重算；
 * 含税单价由包按 金额 ÷ 数量 换算（服务商要单价时）。
 *
 * @param name 商品名称（不含税收分类简称，服务商按编码加 *简称*）
 * @param taxCode 税收分类编码（19 位数字）
 * @param spec 规格型号（可空）
 * @param unit 单位（可空）
 * @param quantity 数量（大于 0）
 * @param amount 含税金额（大于 0）
 * @param taxRate 税率（0 到 1 之间，如 0.13）
 * @param taxAmount 税额（与金额同币种，不大于金额）
 */
public record InvoiceLine(
        String name,
        String taxCode,
        String spec,
        String unit,
        BigDecimal quantity,
        Money amount,
        BigDecimal taxRate,
        Money taxAmount) {

    public InvoiceLine {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("line name is required");
        }
        if (taxCode == null || !taxCode.matches("\\d{19}")) {
            throw new IllegalArgumentException("tax code must be 19 digits");
        }
        Objects.requireNonNull(quantity, "quantity");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(taxRate, "taxRate");
        Objects.requireNonNull(taxAmount, "taxAmount");
        if (quantity.signum() <= 0) {
            throw new IllegalArgumentException("quantity must be positive");
        }
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (taxRate.signum() < 0 || taxRate.compareTo(BigDecimal.ONE) >= 0) {
            throw new IllegalArgumentException("tax rate must be in [0, 1)");
        }
        if (!taxAmount.currency().equals(amount.currency())) {
            throw new IllegalArgumentException("tax amount currency differs from amount");
        }
        if (taxAmount.isNegative() || taxAmount.greaterThan(amount)) {
            throw new IllegalArgumentException("tax amount must be within [0, amount]");
        }
    }

    /** 不含税金额 = 金额 − 税额。 */
    public Money amountExcludingTax() {
        return amount.minus(taxAmount);
    }
}
