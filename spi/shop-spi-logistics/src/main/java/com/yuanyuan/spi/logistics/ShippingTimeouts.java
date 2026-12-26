package com.yuanyuan.spi.logistics;

/**
 * 契约方法的运行时超时（{@code @SpiOperation#timeoutMs}）。包内 HTTP 自己有超时（EasyPost 面单与轨迹连接 3 秒、读 10 秒，地址校验连接 2 秒、读
 * 3 秒，均不重试），运行时的超时只作兜底，取大于包内最坏耗时的值，免得包内请求还在进行时平台先判成结果未知。
 */
public final class ShippingTimeouts {

    /** 比价、购买面单（未带报价时先比价再购买，两次请求）、查已购、作废、交接。 */
    public static final long LABEL_MS = 30_000;

    /** 地址校验（买家在等；包内最坏约 2 + 3 秒）。 */
    public static final long ADDRESS_MS = 8_000;

    /** 轨迹订阅与查询、下载面单。 */
    public static final long QUERY_MS = 15_000;

    /** 预计送达（买家在等；契约 1.4）：短于其他查询，超时平台回退自己的时效表。 */
    public static final long DELIVERY_TIME_MS = 2_500;

    private ShippingTimeouts() {}
}
