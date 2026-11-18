package com.yuanyuan.spi.tax;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;

/**
 * 计税行。
 *
 * @param lineRef 行键（计价阶段的行键或订单行 id；提交后交易行的 {@code lineRef} 即它）
 * @param quantity 数量，可为 {@code null}；非整数或非正数时引擎可以不传
 * @param amount 应税金额（已扣除优惠，不为负）
 * @param taxCode 商品税码，可为 {@code null}
 */
public record TaxCalculationLine(String lineRef, Quantity quantity, Money amount, String taxCode) {}
