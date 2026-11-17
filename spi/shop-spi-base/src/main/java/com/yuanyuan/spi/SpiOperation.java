package com.yuanyuan.spi;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标在契约（入口接口或端口）的方法上：这个操作是否经运行时熔断、超时多少（平台 SPI 计划 W5-2，变更 platform-spi #200 起）。
 *
 * <p>不标注的方法：不经熔断，超时取运行时的缺省值（{@code shop.spi.provider-timeout-ms}）。查询、补偿、对账这类「平台必须能发出去」的操作
 * 一般不经熔断；建单、确认、退款这类会占用外部资源的写操作经熔断。
 *
 * <p>熔断按「包 code [- 分组] [@ 非默认连接 id]」计数，例如 {@code stripe}、{@code easypost-address}、{@code stripe@stripe-s1024}；
 * 熔断打开时运行时抛 {@link SpiException#notSent} 的异常，请求没有发出。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface SpiOperation {

    /** 是否经运行时熔断。 */
    boolean breaker() default false;

    /** 熔断分组：同一个包里要单独计数的一组操作（如物流的地址校验 {@code address}）；空表示包的默认熔断。 */
    String breakerGroup() default "";

    /** 本操作的超时（毫秒）；0 表示用运行时缺省值。配置 {@code shop.spi.timeout-ms.<接口全名>#<方法名>} 可以覆盖。 */
    long timeoutMs() default 0;
}
