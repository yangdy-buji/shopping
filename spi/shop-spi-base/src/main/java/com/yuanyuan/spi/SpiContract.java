package com.yuanyuan.spi;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标在能力契约的入口接口上（如 {@code SupplierProvider}）：能力名与契约版本。运行时加载业务包时按它校验业务包声明的契约版本范围。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SpiContract {

    /** 能力名，如 {@code supply}、{@code payment}；与契约包名 {@code com.yuanyuan.spi.<能力>} 一致。 */
    String capability();

    /** 契约的语义化版本（{@code 主.次}）：小版本只允许加，破坏性改动升大版本。 */
    String version();
}
