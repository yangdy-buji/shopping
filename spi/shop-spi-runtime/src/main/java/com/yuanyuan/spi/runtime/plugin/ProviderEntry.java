package com.yuanyuan.spi.runtime.plugin;

import com.yuanyuan.spi.CapabilityProvider;

/**
 * 一个包里的一个提供方实例。
 *
 * @param code 提供方 code（{@code descriptor().code()}）
 * @param packageCode 所在包的 code（清单 installId）
 * @param packageVersion 所在包的版本
 * @param classLoader 所在包的类加载器（调用期间作为线程上下文类加载器）
 */
public record ProviderEntry(
        String code, CapabilityProvider instance, String packageCode, String packageVersion, ClassLoader classLoader) {}
