package com.yuanyuan.channel.payment.domain;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.beans.factory.annotation.Qualifier;

/**
 * 标注支付渠道的旧实现 bean（模块 channel-payment-legacy，平台 SPI 计划 M5）：{@code PaymentCutoverRouter} 按这个限定拿到旧实现，
 * 开关 {@code spi.cutover.payment} 为 0 时使用。MC 删除旧模块时一并删除。
 */
@Qualifier
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE, ElementType.PARAMETER, ElementType.FIELD})
public @interface LegacyImpl {}
