package com.yuanyuan.growth.api;

import java.time.Instant;
import java.util.List;

/**
 * link-in-bio 条目管理（平台 SPI 计划 G4；后台「社媒账号 → 主页链接」）。查看 growth:read，增改 growth:edit。
 * 自动条目：Instagram / TikTok 变体发布后置顶（{@code growth.bio.pin-days} 天后过期）；手工条目：运营指定商品或买家站路径，系统建一条追踪短链。
 */
public interface BioAdminApi {

    /** 账号的全部条目（含过期与隐藏），按位置与开始时间。 */
    List<BioEntryView> list(long accountId);

    /**
     * 新建手工条目：targetPath 为买家站内路径（以 / 开头）；给了 productId 且没给路径时指向该商品页。短链 utm_source = 账号平台、
     * utm_medium = social、utm_campaign = bio、utm_content = bio_<条目 id 的 base36>。
     */
    BioEntryView create(CreateBioEntryCommand command);

    /** 改标题、位置、起止时间、状态（ACTIVE / HIDDEN）；乐观锁。 */
    BioEntryView update(UpdateBioEntryCommand command);

    record CreateBioEntryCommand(
            long accountId,
            String title,
            Long productId,
            String targetPath,
            Long imageAssetId,
            Integer position,
            Instant startsAt,
            Instant endsAt,
            long operatorId) {}

    record UpdateBioEntryCommand(
            long entryId,
            int expectedVersion,
            String title,
            Integer position,
            Instant startsAt,
            Instant endsAt,
            String status,
            long operatorId) {}

    /**
     * @param source AUTO（发布后自动置顶）/ MANUAL
     * @param visible 当前会在 bio 页展示（启用、在有效期内、引用商品可售）
     */
    record BioEntryView(
            long entryId,
            long accountId,
            int position,
            String title,
            Long imageAssetId,
            long shortLinkId,
            String shortUrl,
            Long productId,
            Long variantId,
            String source,
            Instant startsAt,
            Instant endsAt,
            String status,
            boolean visible,
            int version,
            Instant createdAt) {}
}
