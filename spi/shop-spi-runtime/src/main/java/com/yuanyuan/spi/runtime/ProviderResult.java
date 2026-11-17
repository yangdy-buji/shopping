package com.yuanyuan.spi.runtime;

/**
 * 一次提供方调用的结果与选中的提供方（SPI 规范页「调用规范」：选中的提供方 code 与连接 id 要落到单据上，之后按单据定向）。
 *
 * @param providerCode 选中的提供方 code
 * @param connectionId 用的连接 id
 * @param value 返回值
 */
public record ProviderResult<R>(String providerCode, String connectionId, R value) {}
