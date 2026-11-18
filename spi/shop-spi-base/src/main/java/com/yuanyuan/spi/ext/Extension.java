package com.yuanyuan.spi.ext;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 扩展实现的匹配条件（专题 §9.2）。平台默认实现同时是 Spring Bean，并继承 shop-spi-runtime 的 {@code PlatformExtension}（平台 SPI 计划 R3）。
 *
 * <p>同一扩展点上 match + priority 不能重复（启动校验）。排序：priority 小的先；相同时平台实现先于带 seller 条件的实现；再按类名，保证确定。
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface Extension {
    Class<? extends ExtensionPoint> point();

    /**
     * 匹配表达式，语法见 {@link ExtensionMatch}，如 {@code tag:plat.oversize}、{@code attr:plat.packing_slip=GIFT}、{@code seller:1024}、
     * {@code fulfillment:VOUCHER}、{@code denied:CARTABLE}、{@code biz:self.vsmall.2c}、{@code *}；可用 {@code &&} 组合。
     */
    String match();

    int priority() default 100;
}
