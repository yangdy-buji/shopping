package com.yuanyuan.spi.supply;

/**
 * 契约方法的运行时超时（{@code @SpiOperation#timeoutMs}），只作兜底：包内 HTTP 自己设连接 / 读取超时，取小于这里的值，免得包内请求还在进行时
 * 平台先判成结果未知。
 */
public final class SupplyTimeouts {

    /** 写操作（提交、付款、取消、改址、索赔）。 */
    public static final long WRITE_MS = 60_000;

    /** 单个查询（订单、索赔、追踪、余额）。 */
    public static final long QUERY_MS = 30_000;

    /** 批量查询与同步（目录、库存、运费、批量订单）。 */
    public static final long BATCH_MS = 120_000;

    /** 本地计算（验签、解析、应答体）。 */
    public static final long LOCAL_MS = 5_000;

    private SupplyTimeouts() {}
}
