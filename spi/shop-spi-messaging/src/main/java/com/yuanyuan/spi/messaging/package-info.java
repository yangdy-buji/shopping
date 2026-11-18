/**
 * 消息能力契约（平台 SPI 计划 M1；SPI 规范页「能力提供方的统一外形」、通知页 §3「渠道用 SPI 接入」）。入口 {@link
 * com.yuanyuan.spi.messaging.MessagingProvider}：可选的邮件端口与短信端口。
 *
 * <p>收件地址与正文是个人信息：只用于本次发送，模型的 {@code toString}、包的日志与异常消息都不得包含（TCK 校验）。供应商明确拒绝（终态，重试无意义）
 * 用返回值 {@link com.yuanyuan.spi.messaging.SendOutcome.Rejected} 表达；这次没发出去、稍后可以再试的故障抛 {@link com.yuanyuan.spi.SpiException}
 * （{@code RETRYABLE}、{@code RATE_LIMITED}、{@code AUTH_FAILED}）。平台（channel-messaging）把前者记为 FAILED 终态、后者交给通知的重投。
 */
package com.yuanyuan.spi.messaging;
