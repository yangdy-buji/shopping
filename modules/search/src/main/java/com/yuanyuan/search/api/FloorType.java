package com.yuanyuan.search.api;

/** 首页楼层类型（home_config.floor_type）；ANNOUNCEMENT 是全站顶部公告，借用同一张表与发布流程。 */
public enum FloorType {
    BANNER,
    CATEGORY_ENTRY,
    PRODUCT_LIST,
    RECENTLY_VIEWED,
    COUPON_ENTRY,
    /** 全站顶部公告（只用于页面 SITE，不是首页楼层；变更 iteration-5 #1044）：content 为 {text, link?}。 */
    ANNOUNCEMENT
}
