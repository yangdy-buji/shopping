package com.yuanyuan.spi.invoice;

/**
 * 契约方法的运行时超时（{@code @SpiOperation#timeoutMs}）。包内 HTTP 自己有超时（连接 3 秒、读 10 秒，换 token 另算一次请求），运行时的超时只作兜底，
 * 取大于包内最坏耗时的值。
 */
public final class InvoiceTimeouts {

    /** 开蓝票、红冲（可能先换 token、遇到“请求号重复”再查一次）。 */
    public static final long WRITE_MS = 40_000;

    /** 查询。 */
    public static final long QUERY_MS = 30_000;

    private InvoiceTimeouts() {}
}
