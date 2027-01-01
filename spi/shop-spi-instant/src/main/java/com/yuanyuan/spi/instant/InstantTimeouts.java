package com.yuanyuan.spi.instant;

/** 契约方法的运行时超时（{@code @SpiOperation#timeoutMs}）。包内 HTTP 自己有超时，这里只作兜底，取大于包内最坏耗时的值。 */
public final class InstantTimeouts {

    /** 询价（买家可能在等）。 */
    public static final long QUOTE_MS = 9_000;

    /** 下单、取消。 */
    public static final long WRITE_MS = 15_000;

    /** 查单、取消试算、解析推送。 */
    public static final long QUERY_MS = 15_000;

    private InstantTimeouts() {}
}
