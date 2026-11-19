/**
 * 分析服务能力契约（平台 SPI 计划 K2；引流页「交易漏斗分析」，待定 K2-1 方案：新契约 {@code shop-spi-analytics}，不塞进消息类契约）。
 * 入口 {@link com.yuanyuan.spi.analytics.AnalyticsSinkProvider}：批量采集必备，漏斗查询为可选端口。
 *
 * <p>事件名与属性白名单、个人信息守卫、同意判定与发件箱都在平台侧（analytics 模块），包只负责把标准事件翻译成提供方的接口。
 */
package com.yuanyuan.spi.analytics;
