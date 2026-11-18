package com.yuanyuan.spi.support;

/** 契约方法的运行时超时（{@code @SpiOperation#timeoutMs}），只作兜底：取大于包内最坏耗时的值。 */
public final class SupportTimeouts {

    /** 入站验签与解析（本地计算；webhook 发送方通常 10 秒超时）。 */
    public static final long INBOUND_MS = 5_000;

    /** 出站调用工具接口（取会话、回写字段、删除会话）。 */
    public static final long OUTBOUND_MS = 15_000;

    private SupportTimeouts() {}
}
