/**
 * 业务扩展点的公共声明（SPI 规范页「业务扩展点的统一外形」；平台 SPI 计划 R3 从 common-core 的 {@code com.yuanyuan.common.ext} 搬来，放在共享白名单
 * {@code com.yuanyuan.spi} 下，包里的实现也能用）：标记接口 {@link com.yuanyuan.spi.ext.ExtensionPoint}、扩展点声明
 * {@link com.yuanyuan.spi.ext.ExtensionPointSpec}、实现的匹配条件 {@link com.yuanyuan.spi.ext.Extension} 与表达式
 * {@link com.yuanyuan.spi.ext.ExtensionMatch}、匹配用的上下文组装 {@link com.yuanyuan.spi.ext.ExtFacts}、标签可影响的能力
 * {@link com.yuanyuan.spi.ext.Capability}。执行在 shop-spi-runtime。
 */
package com.yuanyuan.spi.ext;
