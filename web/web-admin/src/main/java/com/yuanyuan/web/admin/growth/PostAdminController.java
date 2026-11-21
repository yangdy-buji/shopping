package com.yuanyuan.web.admin.growth;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostAdminApi;
import com.yuanyuan.growth.api.PostAdminApi.CheckIssue;
import com.yuanyuan.growth.api.PostAdminApi.PostSummary;
import com.yuanyuan.growth.api.PostAdminApi.PostView;
import com.yuanyuan.growth.api.PostAdminApi.VariantView;
import com.yuanyuan.growth.api.PostDraftApi;
import com.yuanyuan.growth.api.PostStatus;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 社媒帖子（平台 SPI 计划 G2，变更 platform-spi #710–#729；页面「营销与导购 → 社媒帖子」）。查看 growth:read；建帖、编辑、出图、提交审核、
 * 归档 growth:edit；审核通过 / 驳回、排期 growth:review（动作网关 N2 合并后审核改为收件箱批准）。写操作带 Idempotency-Key（可选），
 * 审核、驳回、排期、归档写审计。检查问题的说明按请求语言出文案（后台中文）。64 位 id 以字符串返回。
 */
@Tag(name = "admin-growth-post")
@RestController
@RequestMapping("/api/admin/v1/growth")
class PostAdminController {

    private final PostAdminApi posts;
    private final PostDraftApi drafts;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;
    private final ShopMessages messages;

    PostAdminController(
            PostAdminApi posts,
            PostDraftApi drafts,
            AuditApi audit,
            AdminIdempotency idempotency,
            ShopMessages messages) {
        this.posts = posts;
        this.drafts = drafts;
        this.audit = audit;
        this.idempotency = idempotency;
        this.messages = messages;
    }

    // ---------------------------------------------------------------- DTO

    record GrwStatusResponse(
            boolean enabled,
            boolean aiCreative,
            boolean renderAvailable,
            int minStockForPost,
            long scheduleMinGapMinutes,
            int warmupDays,
            boolean bio,
            boolean offerPause,
            boolean channelCoupon) {}

    /** @param message 说明（按请求语言） */
    record GrwIssue(
            String code,
            String variantId,
            String detail,
            String refId,
            String matched,
            int start,
            int end,
            String messageKey,
            String message) {}

    record GrwAsset(String assetId, String previewUrl, boolean usable, String reason, String reasonMessage) {}

    record GrwLimits(
            int maxTextLength,
            int maxHashtags,
            int minMedia,
            int maxMedia,
            boolean clickableLink,
            List<String> ratios) {}

    record GrwVariant(
            String variantId,
            String platform,
            String accountId,
            String text,
            List<String> hashtags,
            List<GrwAsset> assets,
            String overlayText,
            String linkUrl,
            String shortLinkId,
            String shortUrl,
            String utmContent,
            Instant scheduledAt,
            String publishMode,
            String publishStatus,
            String taskStatus,
            Instant taskDueAt,
            List<GrwIssue> violations,
            GrwLimits limits,
            int textLength,
            String providerCode,
            String externalPostId,
            String externalUrl,
            Instant publishedAt,
            String publishError) {}

    record GrwPost(
            String postId,
            String status,
            String source,
            String topic,
            String title,
            String body,
            List<String> sellingPoints,
            String cta,
            List<String> hashtags,
            String campaignId,
            String campaignCode,
            String trendTopicId,
            String trendEvidence,
            List<String> productIds,
            String aiStatus,
            String aiCallId,
            String reviewNote,
            String submittedBy,
            Instant submittedAt,
            String approvedBy,
            Instant approvedAt,
            Instant scheduledAt,
            List<GrwIssue> issues,
            Instant checkedAt,
            List<GrwVariant> variants,
            int version,
            String createdBy,
            Instant createdAt,
            Instant updatedAt,
            String pauseReason,
            Instant pausedAt,
            Instant resumeSuggestedAt) {}

    record GrwPostRow(
            String postId,
            String status,
            String source,
            String topic,
            String title,
            List<String> platforms,
            String campaignId,
            Instant scheduledAt,
            String approvedBy,
            int version,
            Instant createdAt,
            Instant updatedAt) {}

    record GrwPostPage(List<GrwPostRow> items, long total, int page, int size) {}

    /**
     * @param platforms PINTEREST / INSTAGRAM / FACEBOOK / TIKTOK / X
     * @param accountIds 与 platforms 对应的账号（可空或比 platforms 短）
     */
    record GrwCreatePostRequest(
            String topic,
            String campaignId,
            String trendTopicId,
            String trendEvidence,
            List<String> productIds,
            List<String> platforms,
            List<String> accountIds,
            boolean useAi) {}

    record GrwEditPostRequest(int version, String title, String body, String campaignId) {}

    record GrwEditVariantRequest(
            int version,
            String accountId,
            String text,
            List<String> hashtags,
            List<String> assetIds,
            String overlayText,
            Instant scheduledAt) {}

    record GrwSubmitRequest(int version, Instant scheduledAt) {}

    record GrwReviewRequest(int version, String note) {}

    record GrwScheduleRequest(int version, Instant scheduledAt) {}

    record GrwVersionRequest(int version) {}

    record GrwCheckResponse(boolean passed, List<GrwIssue> issues, Instant checkedAt) {}

    record GrwRenderRequest(String template, String ratio) {}

    record GrwRenderResponse(String assetId, String previewUrl, int width, int height) {}

    // ---------------------------------------------------------------- 读

    @Operation(operationId = "growthStatus", summary = "引流开关与参数")
    @GetMapping("/status")
    @RequirePermission(Permissions.GROWTH_READ)
    GrwStatusResponse status() {
        PostAdminApi.Status s = posts.status();
        return new GrwStatusResponse(
                s.enabled(),
                s.aiCreative(),
                s.renderAvailable(),
                s.minStockForPost(),
                s.scheduleMinGapMinutes(),
                s.warmupDays(),
                s.bio(),
                s.offerPause(),
                s.channelCoupon());
    }

    @Operation(operationId = "growthPosts", summary = "帖子列表（状态、活动、关键词）")
    @GetMapping("/posts")
    @RequirePermission(Permissions.GROWTH_READ)
    GrwPostPage list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String campaignId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PostStatus st = null;
        if (status != null && !status.isBlank()) {
            try {
                st = PostStatus.valueOf(status.strip());
            } catch (IllegalArgumentException e) {
                throw new BizException(GrowthError.GRW_INVALID);
            }
        }
        PageResult<PostSummary> r = posts.list(new PostAdminApi.PostFilter(st, optId(campaignId), keyword, page, size));
        return new GrwPostPage(
                r.items().stream().map(PostAdminController::row).toList(), r.total(), r.page(), r.size());
    }

    @Operation(operationId = "growthPost", summary = "帖子详情（变体、短链、素材预览、检查结果）")
    @GetMapping("/posts/{postId}")
    @RequirePermission(Permissions.GROWTH_READ)
    GrwPost get(@PathVariable String postId) {
        return post(posts.get(id(postId)));
    }

    // ---------------------------------------------------------------- 写

    @Operation(operationId = "growthCreatePost", summary = "新建帖子（AI 生成创意与各平台变体，或空白模板）")
    @PostMapping("/posts")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwPost create(
            @RequestBody GrwCreatePostRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        List<PostDraftApi.VariantTarget> targets = new ArrayList<>();
        List<String> platforms = req.platforms() == null ? List.of() : req.platforms();
        for (int i = 0; i < platforms.size(); i++) {
            Platform pf = Platform.parse(platforms.get(i));
            if (pf == null) {
                throw new BizException(GrowthError.GRW_PLATFORM_INVALID);
            }
            String acc = req.accountIds() != null && i < req.accountIds().size()
                    ? req.accountIds().get(i)
                    : null;
            targets.add(new PostDraftApi.VariantTarget(pf, optId(acc)));
        }
        String requestId = idempotencyKey == null || idempotencyKey.isBlank()
                ? "admin:" + UUID.randomUUID()
                : "admin:" + p.accountId() + ":" + idempotencyKey.strip();
        if (requestId.length() > 64) {
            requestId = "admin:" + UUID.nameUUIDFromBytes(requestId.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        PostView v = drafts.createDraft(new PostDraftApi.CreatePostDraftCommand(
                requestId,
                req.topic(),
                optId(req.campaignId()),
                optId(req.trendTopicId()),
                req.trendEvidence(),
                req.productIds() == null
                        ? List.of()
                        : req.productIds().stream().map(PostAdminController::id).toList(),
                targets,
                req.useAi(),
                PostDraftApi.SOURCE_MANUAL,
                p.accountId()));
        return post(v);
    }

    @Operation(operationId = "growthEditPost", summary = "改创意标题、正文与活动（审核通过后修改会撤出发布队列、回到草稿）")
    @PutMapping("/posts/{postId}")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwPost edit(
            @PathVariable String postId,
            @RequestBody GrwEditPostRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.post.edit",
                idempotencyKey,
                Map.of("postId", postId, "body", req),
                GrwPost.class,
                () -> post(posts.editPost(new PostAdminApi.EditPostCommand(
                        id(postId), req.version(), req.title(), req.body(), optId(req.campaignId()), p.accountId()))));
    }

    @Operation(operationId = "growthEditVariant", summary = "改一个平台变体（账号、文案、话题标签、素材、叠字、时间）")
    @PutMapping("/posts/{postId}/variants/{variantId}")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwPost editVariant(
            @PathVariable String postId,
            @PathVariable String variantId,
            @RequestBody GrwEditVariantRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.variant.edit",
                idempotencyKey,
                Map.of("postId", postId, "variantId", variantId, "body", req),
                GrwPost.class,
                () -> post(posts.editVariant(new PostAdminApi.EditVariantCommand(
                        id(postId),
                        id(variantId),
                        req.version(),
                        optId(req.accountId()),
                        req.text(),
                        req.hashtags(),
                        req.assetIds() == null
                                ? List.of()
                                : req.assetIds().stream()
                                        .map(PostAdminController::id)
                                        .toList(),
                        req.overlayText(),
                        req.scheduledAt(),
                        p.accountId()))));
    }

    @Operation(operationId = "growthCheckPost", summary = "自动检查（红线、价格、库存、平台限制、素材授权、账号），结果存在帖子上")
    @PostMapping("/posts/{postId}/check")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwCheckResponse check(@PathVariable String postId) {
        PostAdminApi.CheckReport r = posts.check(id(postId));
        return new GrwCheckResponse(r.passed(), issues(r.issues()), r.checkedAt());
    }

    @Operation(operationId = "growthSubmitPost", summary = "提交审核（自动检查全部通过才进入审核）")
    @PostMapping("/posts/{postId}/submit")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwPost submit(
            @PathVariable String postId,
            @RequestBody GrwSubmitRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.post.submit",
                idempotencyKey,
                Map.of("postId", postId, "body", req),
                GrwPost.class,
                () -> post(posts.submitForReview(
                        new PostAdminApi.SubmitCommand(id(postId), req.version(), req.scheduledAt(), p.accountId()))));
    }

    @Operation(operationId = "growthApprovePost", summary = "审核通过：重新检查后写发布队列（人工审核即执行）")
    @PostMapping("/posts/{postId}/approve")
    @RequirePermission(Permissions.GROWTH_REVIEW)
    GrwPost approve(
            @PathVariable String postId,
            @RequestBody GrwReviewRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.post.approve",
                idempotencyKey,
                Map.of("postId", postId, "body", req),
                GrwPost.class,
                () -> {
                    PostView v = posts.approve(
                            new PostAdminApi.ReviewCommand(id(postId), req.version(), req.note(), p.accountId()));
                    audit(p, http, "growth:post:approve", postId, v, req.note());
                    return post(v);
                });
    }

    @Operation(operationId = "growthRejectPost", summary = "驳回：回到草稿并带原因")
    @PostMapping("/posts/{postId}/reject")
    @RequirePermission(Permissions.GROWTH_REVIEW)
    GrwPost reject(
            @PathVariable String postId,
            @RequestBody GrwReviewRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.post.reject",
                idempotencyKey,
                Map.of("postId", postId, "body", req),
                GrwPost.class,
                () -> {
                    PostView v = posts.reject(
                            new PostAdminApi.ReviewCommand(id(postId), req.version(), req.note(), p.accountId()));
                    audit(p, http, "growth:post:reject", postId, v, req.note());
                    return post(v);
                });
    }

    @Operation(operationId = "growthSchedulePost", summary = "改排期（只对已审核通过的帖子；同商品各平台错峰）")
    @PostMapping("/posts/{postId}/schedule")
    @RequirePermission(Permissions.GROWTH_REVIEW)
    GrwPost schedule(
            @PathVariable String postId,
            @RequestBody GrwScheduleRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.post.schedule",
                idempotencyKey,
                Map.of("postId", postId, "body", req),
                GrwPost.class,
                () -> {
                    PostView v = posts.schedule(new PostAdminApi.ScheduleCommand(
                            id(postId), req.version(), req.scheduledAt(), p.accountId()));
                    audit(p, http, "growth:post:schedule", postId, v, null);
                    return post(v);
                });
    }

    @Operation(operationId = "growthResumePost", summary = "重新排期被暂停的帖子（商品下架或无货暂停，恢复可售后由运营确认；重跑检查后写发布任务）")
    @PostMapping("/posts/{postId}/resume")
    @RequirePermission(Permissions.GROWTH_REVIEW)
    GrwPost resume(
            @PathVariable String postId,
            @RequestBody GrwScheduleRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.post.resume",
                idempotencyKey,
                Map.of("postId", postId, "body", req),
                GrwPost.class,
                () -> {
                    PostView v = posts.resume(new PostAdminApi.ScheduleCommand(
                            id(postId), req.version(), req.scheduledAt(), p.accountId()));
                    audit(p, http, "growth:post:resume", postId, v, null);
                    return post(v);
                });
    }

    @Operation(operationId = "growthArchivePost", summary = "归档（撤出发布队列）")
    @PostMapping("/posts/{postId}/archive")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwPost archive(
            @PathVariable String postId,
            @RequestBody GrwVersionRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return idempotency.run(
                "admin:" + p.accountId(),
                "growth.admin.post.archive",
                idempotencyKey,
                Map.of("postId", postId, "body", req),
                GrwPost.class,
                () -> {
                    PostView v =
                            posts.archive(new PostAdminApi.ArchiveCommand(id(postId), req.version(), p.accountId()));
                    audit(p, http, "growth:post:archive", postId, v, null);
                    return post(v);
                });
    }

    @Operation(operationId = "growthRenderImage", summary = "模板出图（买家站 next/og 渲染，登记为自有素材；返回素材 id，加进变体后保存）")
    @PostMapping("/posts/{postId}/variants/{variantId}/render")
    @RequirePermission(Permissions.GROWTH_EDIT)
    GrwRenderResponse render(
            @PathVariable String postId,
            @PathVariable String variantId,
            @RequestBody GrwRenderRequest req,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        PostAdminApi.RenderedImage r = posts.renderImage(
                new PostAdminApi.RenderCommand(id(postId), id(variantId), req.template(), req.ratio(), p.accountId()));
        return new GrwRenderResponse(String.valueOf(r.assetId()), r.previewUrl(), r.width(), r.height());
    }

    // ---------------------------------------------------------------- 工具

    private void audit(
            SessionPrincipal p, HttpServletRequest http, String action, String postId, PostView v, String note) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("status", v.status().name());
        detail.put("version", v.version());
        detail.put("variants", v.variants().size());
        detail.put(
                "scheduledAt", v.scheduledAt() == null ? null : v.scheduledAt().toString());
        audit.record(new AuditApi.AuditRecordCommand(
                null, "ADMIN", p.accountId(), 1L, action, "GRW_POST", postId, detail, note, http.getRemoteAddr()));
    }

    private GrwPost post(PostView v) {
        return new GrwPost(
                String.valueOf(v.postId()),
                v.status().name(),
                v.source(),
                v.topic(),
                v.title(),
                v.body(),
                v.sellingPoints(),
                v.cta(),
                v.hashtags(),
                str(v.campaignId()),
                v.campaignCode(),
                str(v.trendTopicId()),
                v.trendEvidence(),
                v.productIds().stream().map(String::valueOf).toList(),
                v.aiStatus(),
                str(v.aiCallId()),
                v.reviewNote(),
                str(v.submittedBy()),
                v.submittedAt(),
                str(v.approvedBy()),
                v.approvedAt(),
                v.scheduledAt(),
                issues(v.issues()),
                v.checkedAt(),
                v.variants().stream().map(this::variant).toList(),
                v.version(),
                String.valueOf(v.createdBy()),
                v.createdAt(),
                v.updatedAt(),
                v.pauseReason(),
                v.pausedAt(),
                v.resumeSuggestedAt());
    }

    private GrwVariant variant(VariantView v) {
        return new GrwVariant(
                String.valueOf(v.variantId()),
                v.platform().name(),
                str(v.accountId()),
                v.text(),
                v.hashtags(),
                v.assets().stream()
                        .map(a -> new GrwAsset(
                                String.valueOf(a.assetId()),
                                a.previewUrl(),
                                a.usable(),
                                a.reason(),
                                a.reasonKey() == null ? null : text(a.reasonKey(), List.of(), a.reason())))
                        .toList(),
                v.overlayText(),
                v.linkUrl(),
                str(v.shortLinkId()),
                v.shortUrl(),
                v.utmContent(),
                v.scheduledAt(),
                v.publishMode(),
                v.publishStatus(),
                v.taskStatus(),
                v.taskDueAt(),
                issues(v.violations()),
                new GrwLimits(
                        v.limits().maxTextLength(),
                        v.limits().maxHashtags(),
                        v.limits().minMedia(),
                        v.limits().maxMedia(),
                        v.limits().clickableLink(),
                        v.limits().ratios()),
                v.textLength(),
                v.providerCode(),
                v.externalPostId(),
                v.externalUrl(),
                v.publishedAt(),
                v.publishError());
    }

    private List<GrwIssue> issues(List<CheckIssue> list) {
        return list.stream()
                .map(i -> new GrwIssue(
                        i.code(),
                        str(i.variantId()),
                        i.detail(),
                        str(i.refId()),
                        i.matched(),
                        i.start(),
                        i.end(),
                        i.messageKey(),
                        text(i.messageKey(), i.args() == null ? List.of() : i.args(), i.code())))
                .toList();
    }

    private String text(String key, List<String> args, String fallback) {
        return messages.text(key, List.copyOf(args), fallback, ShopMessages.currentLocale());
    }

    private static GrwPostRow row(PostSummary s) {
        return new GrwPostRow(
                String.valueOf(s.postId()),
                s.status().name(),
                s.source(),
                s.topic(),
                s.title(),
                s.platforms().stream().map(Enum::name).toList(),
                str(s.campaignId()),
                s.scheduledAt(),
                str(s.approvedBy()),
                s.version(),
                s.createdAt(),
                s.updatedAt());
    }

    private static String str(Long v) {
        return v == null ? null : String.valueOf(v);
    }

    static Long optId(String s) {
        return s == null || s.isBlank() ? null : id(s);
    }

    static long id(String s) {
        try {
            return Long.parseLong(s == null ? "" : s.strip());
        } catch (NumberFormatException e) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
    }
}
