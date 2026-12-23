package com.yuanyuan.search.api;

import java.util.List;
import java.util.Optional;

/** 首页楼层（导购配置，买家端读取；应用内与 CDN 各缓存 60 秒）。 */
public interface HomeApi {

    /** 当前生效的已发布楼层，商品楼层已解析为卡片、类目入口已解析为名称与 slug。 */
    HomeView getHome(String page);

    /**
     * 当前生效的全站顶部公告（变更 iteration-5 #1044）：页面 SITE 下已发布、在生效时间内的第一条；没有时为空，买家端不显示公告条。
     * 与首页一样在本实例缓存 60 秒，后台保存、发布、下线时失效。
     */
    Optional<AnnouncementView> currentAnnouncement();

    /** @param text 公告文字（纯文本） @param link 可选链接（站内路径或 https），没有为 null */
    record AnnouncementView(String text, String link) {}

    /**
     * 当前生效的首页首屏文案（变更 iteration-5 #1045）：页面 SITE 下已发布、在生效时间内的第一条 HERO；没有时为空，买家端用内置文案。
     * 缓存与失效同 {@link #currentAnnouncement()}。
     */
    Optional<HeroView> currentHero();

    /**
     * 首屏文案（都是纯文本）。
     *
     * @param eyebrow 标题上方的小标签，可空
     * @param titleLine1 标题第一行
     * @param titleLine2 标题第二行（强调色），可空
     * @param body 标题下的一段说明，可空
     * @param ctaLabel 主按钮文字，可空（空则用内置文字）
     * @param ctaLink 主按钮链接（站内路径或 https），可空（空则跳到首页楼层或分类页）
     */
    record HeroView(
            String eyebrow, String titleLine1, String titleLine2, String body, String ctaLabel, String ctaLink) {}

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
