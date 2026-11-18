package com.yuanyuan.spi.ext;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 扩展点接口的声明（SPI 规范页「业务扩展点的统一外形」）：执行策略、失败策略、超时与是否允许在数据库事务内调用都写在扩展点上，调用处不传
 * （同一扩展点不会因调用处不同而语义不同）。运行时按这里校验调用方式并执行。
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface ExtensionPointSpec {
    ExecutionPolicy policy();

    FailureMode onFailure();

    /**
     * 单个实现的超时（毫秒，须大于 0）；超时按 {@link #onFailure()} 处理（拒绝时抛「结果未知」的 {@code SpiException}，跳过时当作这个实现没有结果）。
     * 配置 {@code shop.spi.timeout-ms."[扩展点接口全名#方法名]"} 可覆盖。
     */
    long timeoutMs() default 100;

    /**
     * 是否允许在调用方的数据库事务内调用（平台 SPI 计划 R3）。{@code true}：实现在调用线程上执行，能看到调用方的事务与线程变量，超时在实现返回后判定
     * （事务内不能中断）；{@code false}：实现在独立的虚拟线程上执行，超时立即中断并把控制权还给调用方，实现里看不到调用方的事务。
     */
    boolean inTransaction() default true;
}
