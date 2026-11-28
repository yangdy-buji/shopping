package com.yuanyuan.growth.api;

import java.time.Instant;
import java.util.List;

/**
 * link-in-bio 页（平台 SPI 计划 G4 步骤 2；引流页「来源归因 → 2. 短链」：Instagram / TikTok 主页链接指向买家站 {@code /bio}，条目为追踪短链，
 * 点击计数在 analytics）。公开只读：开关 {@code growth.bio} 关闭时没有条目；过期、隐藏、引用商品不可售（下架、无货）的条目不返回。
 */
public interface BioApi {

    /**
     * @param handle 账号名（忽略大小写与 @；同名的 Instagram 与 TikTok 账号合并展示）；空 = 全部启用中的 Instagram / TikTok 账号
     */
    BioPage entries(String handle);

    /**
     * 按账号名的主页是否存在：开关 growth.bio 打开，且有同名（忽略大小写与 @）的启用中 Instagram / TikTok 账号。
     * 不存在时买家站 /bio/{账号名} 返回 404（不做空壳页，2026-11-28 staging 走查）。
     */
    boolean hasPage(String handle);

    /**
     * @param handle 规范化后的账号名（全部账号时为空）
     * @param displayName 账号显示名（全部账号或没有时为空）
     */
    record BioPage(String handle, String displayName, List<BioLink> entries) {}

    /**
     * @param url 追踪短链（go.{基础域名}/{码}）
     * @param imageUrl 已在公开前缀的图（没有为空）
     * @param endsAt 下线时间（没有为空；页面有 5 分钟缓存，买家站渲染时再按它过滤一次）
     */
    record BioLink(long entryId, String title, String url, String imageUrl, Instant endsAt) {}
}
