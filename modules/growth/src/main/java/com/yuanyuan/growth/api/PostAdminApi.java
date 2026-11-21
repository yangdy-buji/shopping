package com.yuanyuan.growth.api;

import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;

/**
 * 帖子后台（平台 SPI 计划 G2）：编辑、自动检查、提交审核、审核（通过 / 驳回）、排期、归档、模板出图。
 *
 * <p>发布队列 {@code grw_publish_task} 只能由审核通过写入（{@link #approve}，之后改时间用 {@link #schedule}，两者经同一个写入器，写入条件含
 * 「帖子已审核通过」）；审核通过后再编辑会把帖子置回 DRAFT 并撤出队列。乐观锁：帖子与其变体共用帖子的 version，每次修改 +1。
 * 总开关 growth.enabled 关闭时写操作一律 GRW_DISABLED。
 */
public interface PostAdminApi {

    /** 开关与参数（后台据此只读或提示）。 */
    Status status();

    PostView get(long postId);

    PageResult<PostSummary> list(PostFilter filter);

    /** 改创意的标题、正文与活动（审核通过后修改会回到草稿）。 */
    PostView editPost(EditPostCommand command);

    /**
     * 改一个变体：账号、文案、话题标签、素材、叠字、希望发布的时间。素材先 {@code releaseUsage} 再 {@code bindUsage}（社媒授权），
     * 有不可用的素材时整个保存失败（GRW_ASSET_UNUSABLE，details.issues 带原因）；文案保存时跑内容检查，违规标在变体上（不拦保存）。
     */
    PostView editVariant(EditVariantCommand command);

    /** 自动检查（无副作用）：红线、价格与售价、在售与库存、平台限制、素材授权、账号。 */
    CheckReport check(long postId);

    /** 提交审核：自动检查全部通过才进入 IN_REVIEW；否则抛第一类问题的错误码（details.issues 带全部问题）并把结果存在帖子上。 */
    PostView submitForReview(SubmitCommand command);

    /**
     * 审核通过（人工审核即执行；动作网关 N2 合并后改为收件箱批准调用）：重新跑一遍自动检查，通过则置 APPROVED、记审核人，按排期为每个变体写
     * 发布任务后置 SCHEDULED；新账号在预热期内的变体只写「人工发」任务。
     */
    PostView approve(ReviewCommand command);

    /** 驳回：回到 DRAFT 并带原因。 */
    PostView reject(ReviewCommand command);

    /** 改排期（只对已审核通过的帖子，否则 GRW_NOT_APPROVED）：同一商品在不同平台按最小间隔错开。 */
    PostView schedule(ScheduleCommand command);

    /** 归档：撤出发布队列（已发布的不能归档）。 */
    PostView archive(ArchiveCommand command);

    /**
     * 重新排期被暂停的帖子（平台 SPI 计划 G4：引用商品下架或无货时暂停，恢复可售后只建议、由运营一键重新排期，不自动恢复）：重跑自动检查，
     * 通过则回到审核通过并为尚未发出的变体重新写发布任务（错峰同 {@link #schedule}）；不是 PAUSED 为 GRW_POST_STATE。审核人保留（内容未改）。
     */
    PostView resume(ScheduleCommand command);

    /**
     * 模板出图：用变体的第一张社媒可用素材 + 叠字 / 标题 + 售价，经买家站 next/og 渲染指定比例的 PNG，存对象存储（私有），登记为 OWN 素材（授权全部范围）。
     * 返回素材 id，由调用方加进变体的素材再保存。
     */
    RenderedImage renderImage(RenderCommand command);

    /** 素材授权变更后：把引用了这些变体、尚未发布的帖子置回草稿并撤出队列；返回受影响的帖子数。 */
    int revertForUnlicensedAssets(List<Long> variantIds, long operatorId);

    // ---------------------------------------------------------------- 命令

    /**
     * @param status 状态精确匹配（可空）
     * @param page 从 1 开始
     */
    record PostFilter(PostStatus status, Long campaignId, String keyword, int page, int pageSize) {}

    record EditPostCommand(
            long postId, int expectedVersion, String title, String body, Long campaignId, long operatorId) {}

    /**
     * @param hashtags 不带 #（带了也会去掉）
     * @param assetIds 素材库 id（顺序即发布顺序）
     * @param scheduledAt 希望发布的时间（UTC，可空 = 提交审核时的统一时间）
     */
    record EditVariantCommand(
            long postId,
            long variantId,
            int expectedVersion,
            Long accountId,
            String text,
            List<String> hashtags,
            List<Long> assetIds,
            String overlayText,
            Instant scheduledAt,
            long operatorId) {}

    /** @param scheduledAt 统一的发布时间（UTC，可空 = 审核通过即发）；各变体自己设了时间的以变体为准 */
    record SubmitCommand(long postId, int expectedVersion, Instant scheduledAt, long operatorId) {}

    record ReviewCommand(long postId, int expectedVersion, String note, long operatorId) {}

    /** @param scheduledAt 新的统一时间（UTC，可空 = 立即）；各变体按错峰重新排 */
    record ScheduleCommand(long postId, int expectedVersion, Instant scheduledAt, long operatorId) {}

    record ArchiveCommand(long postId, int expectedVersion, long operatorId) {}

    /**
     * @param template main-title（主图 + 标题）、price-badge（主图 + 价格角标）、collage（多图拼接，最多 4 张）
     * @param ratio 1:1、4:5、2:3、9:16
     */
    record RenderCommand(long postId, long variantId, String template, String ratio, long operatorId) {}

    record RenderedImage(long assetId, String previewUrl, int width, int height) {}

    // ---------------------------------------------------------------- 视图

    /**
     * @param enabled 总开关 growth.enabled（关闭时后台只读）
     * @param aiCreative 开关 growth.ai-creative
     * @param renderAvailable 模板出图已配置（买家站内网地址与签名密钥）
     * @param bio 开关 growth.bio（G4）
     * @param offerPause 开关 growth.offer-pause（G4）
     * @param channelCoupon 开关 growth.channel-coupon（G4）
     */
    record Status(
            boolean enabled,
            boolean aiCreative,
            boolean renderAvailable,
            int minStockForPost,
            long scheduleMinGapMinutes,
            int warmupDays,
            boolean bio,
            boolean offerPause,
            boolean channelCoupon) {}

    /**
     * @param code 问题类别：CONTENT（红线与违禁词，detail 为违规码）、PRICE_MISMATCH、STOCK_TOO_LOW、PRODUCT_NOT_ON_SALE、ASSET_UNUSABLE
     *     （detail 为原因）、TEXT_TOO_LONG、TOO_MANY_HASHTAGS、TOO_MANY_MEDIA、MEDIA_REQUIRED、ACCOUNT_REQUIRED
     * @param variantId 所属变体（帖子级问题为空）
     * @param detail 细分码（违规码、不可用原因等）
     * @param refId 涉及的对象（商品 id、素材 id）
     * @param start 文案里的位置（含，-1 表示无），end 不含：前端高亮
     * @param messageKey 资源 key（中英文）
     */
    record CheckIssue(
            String code,
            Long variantId,
            String detail,
            Long refId,
            String matched,
            int start,
            int end,
            String messageKey,
            List<String> args) {}

    record CheckReport(boolean passed, List<CheckIssue> issues, Instant checkedAt) {}

    /** 平台限制（G3 前的静态表）。 */
    record PlatformLimits(
            int maxTextLength,
            int maxHashtags,
            int minMedia,
            int maxMedia,
            boolean clickableLink,
            List<String> ratios) {}

    /** @param previewUrl 后台预览地址（自有存储为短时签名地址，外部原图为原地址） */
    record VariantAsset(long assetId, String previewUrl, boolean usable, String reason, String reasonKey) {}

    /**
     * @param linkUrl 帖子里放的链接（Pinterest 为商品页 + UTM；Instagram、TikTok 正文不放链接，走 bio；其余为短链）
     * @param shortUrl 变体自己的短链（utm_content = pv_变体 id 的 base36）
     * @param publishMode AUTO / MANUAL（新账号预热期只人工发）
     * @param taskStatus 发布任务状态（没有任务为空）：PENDING / RUNNING / DONE / FAILED / CANCELLED
     */
    record VariantView(
            long variantId,
            Platform platform,
            Long accountId,
            String text,
            List<String> hashtags,
            List<VariantAsset> assets,
            String overlayText,
            String linkUrl,
            Long shortLinkId,
            String shortUrl,
            String utmContent,
            Instant scheduledAt,
            String publishMode,
            String publishStatus,
            String taskStatus,
            Instant taskDueAt,
            List<CheckIssue> violations,
            PlatformLimits limits,
            int textLength,
            String providerCode,
            String externalPostId,
            String externalUrl,
            Instant publishedAt,
            String publishError) {}

    /**
     * @param aiStatus OK / FALLBACK（AI 输出不可用，给了空白模板）/ UNAVAILABLE（AI 未开启或不可用）/ NONE（未用 AI）
     * @param issues 最近一次自动检查的问题
     * @param pauseReason 暂停原因（G4：OFF_SHELF:<商品 id> / BANNED:<商品 id> / OUT_OF_STOCK:<商品 id>；未暂停为空）
     * @param resumeSuggestedAt 引用商品已全部恢复可售、建议重新排期的时间（G4；工作台待办 GROWTH_RESUME_SUGGESTED）
     */
    record PostView(
            long postId,
            PostStatus status,
            String source,
            String topic,
            String title,
            String body,
            List<String> sellingPoints,
            String cta,
            List<String> hashtags,
            Long campaignId,
            String campaignCode,
            Long trendTopicId,
            String trendEvidence,
            List<Long> productIds,
            String aiStatus,
            Long aiCallId,
            String reviewNote,
            Long submittedBy,
            Instant submittedAt,
            Long approvedBy,
            Instant approvedAt,
            Instant scheduledAt,
            List<CheckIssue> issues,
            Instant checkedAt,
            List<VariantView> variants,
            int version,
            long createdBy,
            Instant createdAt,
            Instant updatedAt,
            String pauseReason,
            Instant pausedAt,
            Instant resumeSuggestedAt) {}

    record PostSummary(
            long postId,
            PostStatus status,
            String source,
            String topic,
            String title,
            List<Platform> platforms,
            Long campaignId,
            Instant scheduledAt,
            Long approvedBy,
            int version,
            Instant createdAt,
            Instant updatedAt) {}
}
