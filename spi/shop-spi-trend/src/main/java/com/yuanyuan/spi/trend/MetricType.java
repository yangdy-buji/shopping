package com.yuanyuan.spi.trend;

/** 原始值的口径（provider 只报原始值，归一由平台按来源自己的近 30 天分布做）。 */
public enum MetricType {
    /** 0–100 的相对兴趣指数（Google Trends）。 */
    RELATIVE_INDEX_0_100,
    /** 名次（越小越热）。 */
    RANK,
    /** 计数（视频数、搜索次数、订单数）。 */
    COUNT,
    /** 播放量。 */
    VIEWS,
    /** 被提及次数（文章、帖子）。 */
    MENTIONS,
    /** 增长率（0.25 = +25%）。 */
    GROWTH_RATE
}
