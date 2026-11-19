package com.yuanyuan.spi.analytics;

/**
 * 契约的数量与时间上限。包内 HTTP 自己有超时（连接参数 {@code timeout-ms}），{@code @SpiOperation#timeoutMs} 只作兜底，取大于包内最坏耗时的值。
 */
public final class AnalyticsLimits {

    /** 一次 {@code capture} 最多的事件数；超过时包抛 {@code INVALID_REQUEST}、不发请求（平台按此分批）。 */
    public static final int MAX_BATCH = 500;

    /** 采集的运行时超时。 */
    public static final long CAPTURE_MS = 30_000;

    /** 漏斗查询的运行时超时（提供方现算可能要十几秒）。 */
    public static final long QUERY_MS = 60_000;

    /** 一次漏斗查询最多的步骤数。 */
    public static final int MAX_FUNNEL_STEPS = 20;

    private AnalyticsLimits() {}
}
