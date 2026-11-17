package com.yuanyuan.spi.payment;

/**
 * 契约方法的运行时超时（{@code @SpiOperation#timeoutMs}）。包内 HTTP 自己有连接 / 读取超时（Stripe 2 + 10 秒、网络重试 1 次；PayPal 3 + 15 秒，
 * 401 刷新令牌重试一次），运行时的超时只作兜底，取大于包内超时之和的值，免得包内请求还在进行时平台先判成结果未知。
 */
public final class PaymentTimeouts {

    /** 写操作（建单、确认、退款、证据、钱包）。 */
    public static final long WRITE_MS = 60_000;

    /** 查询与补偿类。 */
    public static final long QUERY_MS = 45_000;

    /** 对账与补拉（多页）。 */
    public static final long BATCH_MS = 300_000;

    private PaymentTimeouts() {}
}
