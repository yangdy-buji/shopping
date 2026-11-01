package com.yuanyuan.search.api;

import java.util.List;

/** 首页楼层（导购配置，买家端读取；应用内与 CDN 各缓存 60 秒）。 */
public interface HomeApi {

    /** 当前生效的已发布楼层，商品楼层已解析为卡片、类目入口已解析为名称与 slug。 */
    HomeView getHome(String page);

    record HomeView(String page, List<FloorView> floors) {}

    /**
     * 按楼层类型只填对应字段：BANNER → banners；CATEGORY_ENTRY → categories；PRODUCT_LIST → items；
     * RECENTLY_VIEWED、COUPON_ENTRY 由前端按客户端数据渲染（一期未接入，买家端不展示）。
     */
    record FloorView(
            long id,
            FloorType type,
            String title,
            List<BannerView> banners,
            List<CategoryEntryView> categories,
            List<SearchApi.ItemCardView> items) {}

    record BannerView(String image, String alt, String link) {}

    record CategoryEntryView(long id, String name, String slug, String image) {}
}
