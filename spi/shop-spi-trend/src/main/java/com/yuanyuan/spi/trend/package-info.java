/**
 * 热度来源能力契约（平台 SPI 计划 X1；选品页「热度来源 SPI」、SPI 规范页「能力提供方的统一外形」）。入口 {@link
 * com.yuanyuan.spi.trend.TrendSourceProvider}：静态声明 {@link com.yuanyuan.spi.trend.TrendSourceProfile} 与四个可选端口（发现、验证、时间序列、
 * 推送 / 导入）。提供方只报原始值（{@link com.yuanyuan.spi.trend.MetricType} + rawValue），归一、聚类与打分在平台的 selection 模块。
 *
 * <p>描述、健康检查、调用上下文、凭证、限流与配额、错误分类用 shop-spi-base 的同一套；外部调用前一律 {@code ctx.budget().acquire(...)}。
 */
package com.yuanyuan.spi.trend;
