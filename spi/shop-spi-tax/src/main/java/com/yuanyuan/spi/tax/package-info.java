/**
 * 税务能力契约（平台 SPI 计划 M4；SPI 规范页「能力提供方的统一外形」、交易页「计价流水线」TaxProvider）。入口 {@link
 * com.yuanyuan.spi.tax.TaxEngineProvider}：必备的计算端口与可选的税务交易端口（提交、冲回、交易行）。
 *
 * <p>一次计算只有一个发货地（拆单后的一个分组）；金额一律 {@code Money}（美元，两位小数）。备用税率表不是包：它是平台默认实现，
 * 包不可用、熔断打开或被停用时平台直接按备用税率估算（SPI 规范页「降级路径写在平台一侧」）。渠道故障与请求非法用
 * {@link com.yuanyuan.spi.SpiException} 的分类与 {@link TaxReasons} 原因码表达。
 */
package com.yuanyuan.spi.tax;
