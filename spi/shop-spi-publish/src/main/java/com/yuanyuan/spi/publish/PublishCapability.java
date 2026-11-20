package com.yuanyuan.spi.publish;

/**
 * 发布提供方的能力（{@code descriptor().capabilities()} 用这些名称）。METRICS ↔ {@link PublisherProvider#metrics()}、DELETE ↔
 * {@link PublisherProvider#delete()}、ACCOUNT_LINK ↔ {@link PublisherProvider#accountLink()}（双向，{@link PublishProfileValidator} 与 TCK 校验）；
 * 其余不对应端口。
 */
public enum PublishCapability {
    /** 平台侧原生定时（一期不用，由平台排期）。 */
    NATIVE_SCHEDULING,
    /** 可发到创作者草稿箱（TikTok 未审核应用），由人在手机上最后发出。 */
    DRAFT_TO_INBOX,
    METRICS,
    DELETE,
    /** 一个提供方覆盖多个平台（聚合服务）。 */
    MULTI_PLATFORM,
    /** 经提供方的连接链接授权社媒账号、列出已连接账号（令牌由提供方保管）。 */
    ACCOUNT_LINK
}
