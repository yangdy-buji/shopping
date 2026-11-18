package com.yuanyuan.spi.tax;

import com.yuanyuan.common.Money;

/**
 * 已提交交易的一行（金额为正数）。
 *
 * @param providerLineId 引擎的行 id（Stripe 的 original_line_item；部分冲回时按它定位，平台存在 {@code tax_transaction.line_items}）
 * @param lineRef 行键（来自计算）
 * @param amount 应税金额
 * @param taxAmount 税额
 */
public record TaxTransactionLine(String providerLineId, String lineRef, Money amount, Money taxAmount) {}
