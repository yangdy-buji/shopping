package com.yuanyuan.common.pii;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标注个人信息字段（record 组件或类字段）。{@link PiiRedactor#toLogString(Object)} 输出时按 {@link #value()} 掩码。
 * 把对象写进日志、链路属性前一律用 PiiRedactor，不要直接用 toString。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.RECORD_COMPONENT, ElementType.METHOD, ElementType.PARAMETER})
public @interface Pii {

    PiiType value() default PiiType.GENERIC;
}
