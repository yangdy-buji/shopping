package com.yuanyuan.agent.api;

/**
 * 素材授权范围（平台 SPI 计划 G1，引流页「AI 内容生成」内容红线、模块与数据表 {@code agt_asset}）。一张素材的授权是这些范围的集合，
 * 也是「用途」：引用素材时按用途校验（{@link AssetApi#usable}）。
 */
public enum LicenseScope {
    /** 站内商品页（详情、列表、买家站内运营位）。供应商图片缺省只有这一项（待定 G1-2：律师确认前社媒不可用）。 */
    SITE,
    /** 社媒自然发帖。 */
    SOCIAL_ORGANIC,
    /** 社媒付费广告。 */
    SOCIAL_PAID,
    /** 商品 feed（Google Merchant Center 等）。 */
    FEED
}
