package com.yuanyuan.spi.trend;

/** 契约方法的运行时超时兜底（{@code @SpiOperation#timeoutMs}）：包内 HTTP 自己设更小的超时。 */
public final class TrendTimeouts {

    /** 发现一页、验证一批、取一段序列。 */
    public static final long FETCH_MS = 60_000;

    /** 解析导入载荷（本地计算）。 */
    public static final long LOCAL_MS = 5_000;

    private TrendTimeouts() {}
}
