package com.yuanyuan.spi.tax;

import com.yuanyuan.common.Money;

/**
 * 部分冲回的一行（金额为正数，引擎请求里按自己的约定取负）。
 *
 * @param providerLineId 原交易行的引擎行 id
 * @param lineRef 行键
 * @param amount 冲回的应税金额
 * @param taxAmount 冲回的税额
 */
public record TaxReversalLine(String providerLineId, String lineRef, Money amount, Money taxAmount) {}
