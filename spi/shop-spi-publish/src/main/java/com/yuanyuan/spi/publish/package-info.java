/**
 * 社媒发布能力契约（平台 SPI 计划 G3；引流页「发布 SPI 与排期发布」、SPI 规范页「能力提供方的统一外形」）。入口 {@link
 * com.yuanyuan.spi.publish.PublisherProvider}：静态声明 {@link com.yuanyuan.spi.publish.PublisherProfile}（覆盖的平台与各平台约束）、发布、查状态，
 * 以及三个可选端口（指标、删帖、账号授权）。一个提供方可以覆盖多个平台（聚合服务）；排期、配额、重试与主备路由在平台的 growth 模块。
 *
 * <p>描述、健康检查、调用上下文、凭证、预算、错误分类用 shop-spi-base 的同一套；外部调用前一律 {@code ctx.budget().acquire(...)}。
 */
package com.yuanyuan.spi.publish;
