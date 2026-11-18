package com.yuanyuan.spi.tax;

/**
 * 契约方法的运行时超时（{@code @SpiOperation#timeoutMs}）。包内 HTTP 自己有超时（Stripe Tax 1.5 秒、重试 1 次，行分页另算），运行时的超时只作兜底，
 * 取大于包内最坏耗时的值，免得包内请求还在进行时平台先判成结果未知。
 */
public final class TaxTimeouts {

    /** 计税（买家在等；包内最坏约 2 次 ×（连接 + 读）各 1.5 秒）。 */
    public static final long CALCULATE_MS = 10_000;

    /** 提交、冲回（含交易行分页）。 */
    public static final long WRITE_MS = 30_000;

    /** 读交易行（分页）。 */
    public static final long QUERY_MS = 30_000;

    private TaxTimeouts() {}
}
