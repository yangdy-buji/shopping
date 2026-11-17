package com.yuanyuan.common.log;

import org.slf4j.MDC;

/**
 * 日志里的业务身份（平台 SPI 计划 A7，变更 platform-spi #62）：在处理订单相关请求与事件的入口把业务身份编码放进 MDC，
 * 键 {@value #MDC_KEY}（与 OpenTelemetry 注入的 {@code trace_id} 同为下划线风格）；JSON 日志（非 local profile）自动输出为同名字段。
 *
 * <p>用 try-with-resources 限定作用域，结束时恢复进入前的值（虚拟线程、线程池复用都不会串值）；编码为空时不写、不改动已有值。
 * 编码是业务身份（如 {@code self.vsmall.2c}），不含个人信息。
 */
public final class BizLogContext {

    public static final String MDC_KEY = "biz_code";

    private static final Scope NOOP = () -> {};

    private BizLogContext() {}

    /** 写入业务身份，返回恢复原值的作用域；编码为空返回空操作作用域。 */
    public static Scope open(String bizCode) {
        if (bizCode == null || bizCode.isBlank()) {
            return NOOP;
        }
        String previous = MDC.get(MDC_KEY);
        MDC.put(MDC_KEY, bizCode);
        return () -> {
            if (previous == null) {
                MDC.remove(MDC_KEY);
            } else {
                MDC.put(MDC_KEY, previous);
            }
        };
    }

    /** 当前线程 MDC 里的业务身份，没有为 null。 */
    public static String current() {
        return MDC.get(MDC_KEY);
    }

    /** 作用域：关闭时恢复进入前的值，不抛受检异常。 */
    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
