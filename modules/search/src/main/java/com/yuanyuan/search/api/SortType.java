package com.yuanyuan.search.api;

/** 列表排序（搜索与导购“查询能力”）：综合 = 相关度叠加销量；RATING 在评价上线后才有数据。 */
public enum SortType {
    RELEVANCE,
    SALES,
    PRICE_ASC,
    PRICE_DESC,
    NEWEST,
    RATING
}
