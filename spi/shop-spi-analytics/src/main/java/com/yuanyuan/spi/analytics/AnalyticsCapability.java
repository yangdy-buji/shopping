package com.yuanyuan.spi.analytics;

/** 分析服务能力（名称写进 {@code ProviderDescriptor.capabilities}；与端口的对应由 TCK 的 {@code AnalyticsSinkProviderTck} 校验）。 */
public enum AnalyticsCapability {
    /** 批量采集（{@link AnalyticsSinkProvider#capture}，必备）。 */
    BATCH_CAPTURE,
    /** 匿名 id 与用户 id 关联（批里的 {@link AnalyticsEvent#IDENTIFY} 事件）；不声明时平台不发关联事件。 */
    IDENTIFY,
    /** 漏斗查询（{@link AnalyticsSinkProvider#funnels()}）。 */
    FUNNEL_QUERY
}
