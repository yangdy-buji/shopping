package com.yuanyuan.spi.trend;

/** 信号类别。 */
public enum SignalKind {
    /** 关键词（趋势词）。 */
    KEYWORD,
    /** 文章、榜单里提到的商品。 */
    PRODUCT_MENTION,
    /** 测评 / 开箱视频。 */
    VIDEO,
    /** 榜单条目（带名次）。 */
    RANKING_ITEM,
    /** 站内搜索词。 */
    SEARCH_QUERY
}
