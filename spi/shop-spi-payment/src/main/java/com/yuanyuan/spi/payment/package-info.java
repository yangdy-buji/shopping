/**
 * 支付能力契约（平台 SPI 计划 M5；SPI 规范页「能力提供方的统一外形」、支付页「渠道扩展：Provider SPI」）。入口 {@link
 * com.yuanyuan.spi.payment.PaymentProvider}，五个可选端口：收款、退款、拒付、对账、钱包，外加必备的 webhook 解析。
 *
 * <p>标准模型从平台 {@code ChannelPaymentApi} 的 record 搬来（金额用 {@code Money}，枚举随契约复制一份，常量名与平台一致）。业务结果（卡被拒、
 * 渠道拒绝退款）在返回值里表达，不抛异常；渠道故障与请求非法用 {@link com.yuanyuan.spi.SpiException} 的分类与 {@link PaymentReasons} 原因码表达。
 */
package com.yuanyuan.spi.payment;
