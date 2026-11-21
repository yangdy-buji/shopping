package com.yuanyuan.web.admin.selection;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.selection.api.SelectionReviewApi;
import com.yuanyuan.selection.api.SelectionReviewApi.ActCommand;
import com.yuanyuan.selection.api.SelectionReviewApi.Adjustments;
import com.yuanyuan.selection.api.SelectionReviewApi.AiStatsView;
import com.yuanyuan.selection.api.SelectionReviewApi.ReviewView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.trade.AdminIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 智能选品 · 上架后复盘与 AI 采纳率、命中率（平台 SPI 计划 X4；选品页「上架后复盘」；设计变更 platform-spi #660–#679）。查看 {@code selection:read}，
 * 采纳 / 不采纳 {@code selection:manage}（带 Idempotency-Key 并写审计 {@code SELECTION_REVIEW_ACT}）。雪花 id 以字符串收发。动作网关（N2）合并前
 * 「采纳」= 人工确认即执行。
 */
@Tag(name = "admin-selection")
@RestController
@RequestMapping("/api/admin/v1/selection")
class SelectionReviewAdminController {

    private final SelectionReviewApi reviews;
    private final AuditApi audit;
    private final AdminIdempotency idempotency;

    SelectionReviewAdminController(SelectionReviewApi reviews, AuditApi audit, AdminIdempotency idempotency) {
        this.reviews = reviews;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    /**
     * @param metricsJson 指标 JSON（销量、毛利、流量与渠道、售后、评分、货源、热度走势、预期与对比、同类对照）
     * @param verdict 销量对比预期（资源 key SELECTION_REVIEW_VERDICT.*）
     * @param aiRecommendation 护栏后的 AI 建议（SELECTION_REVIEW_REC.*）；AI 未生成为空
     * @param guardCode 护栏改写原因（SELECTION_REVIEW_GUARD.*）
     * @param delistConditions 满足的下架条件（SELECTION_REVIEW_CONDITION.*）
     * @param imageOptions 调整主图可选的商品图片（详情才有）
     * @param pendingInboxItemId 采纳下架已提交、在「待我处理」等批准的收件箱条目（AGW；没有为空）
     */
    record SelReview(
            String reviewId,
            String listingId,
            String decisionId,
            String offerId,
            String productId,
            String title,
            String imageUrl,
            String period,
            int periodDays,
            Instant windowFrom,
            Instant windowTo,
            LocalDate bizDate,
            String metricsJson,
            String verdict,
            String aiStatus,
            String aiRecommendation,
            String aiRaw,
            String guardCode,
            List<String> delistConditions,
            List<String> reasons,
            Adjustments adjustments,
            String humanAction,
            String actionStatus,
            String actionResultJson,
            String actionNote,
            String actedBy,
            Instant actedAt,
            String outcomeLabel,
            List<String> imageOptions,
            Instant createdAt,
            String pendingInboxItemId) {}

    record SelReviewList(boolean enabled, List<SelReview> items) {}

    /**
     * @param adopt true 采纳 AI 建议并执行，false 不采纳（只记录）
     * @param title 调整：新标题（空则用 AI 建议的标题）
     * @param mainImageUrl 调整：新主图（商品已有图片之一）
     */
    record SelReviewActRequest(Boolean adopt, String note, String title, String mainImageUrl) {}

    @Operation(operationId = "selectionListReviews", summary = "复盘卡片列表（PENDING 待处理 / ACTED 已处理 / ALL）")
    @GetMapping("/reviews")
    @RequirePermission(Permissions.SELECTION_READ)
    SelReviewList list(
            @RequestParam(defaultValue = "PENDING") String status, @RequestParam(defaultValue = "50") int limit) {
        return new SelReviewList(
                reviews.enabled(),
                reviews.reviews(status, limit).stream()
                        .map(SelectionReviewAdminController::view)
                        .toList());
    }

    @Operation(operationId = "selectionGetReview", summary = "复盘卡片详情（指标、AI 建议与理由、护栏、可选主图）")
    @GetMapping("/reviews/{reviewId}")
    @RequirePermission(Permissions.SELECTION_READ)
    SelReview get(@PathVariable String reviewId) {
        return view(reviews.review(id(reviewId)));
    }

    @Operation(
            operationId = "selectionActReview",
            summary = "采纳或不采纳 AI 建议：加推生成帖子草稿、调整提交改标题 / 主图的修改建议、建议下架执行下架；维持 / 观察只记录")
    @PostMapping("/reviews/{reviewId}/act")
    @RequirePermission(Permissions.SELECTION_MANAGE)
    SelReview act(
            @PathVariable String reviewId,
            @RequestBody SelReviewActRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        if (req == null || req.adopt() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        long rid = id(reviewId);
        return idempotency.run(
                "admin:" + p.accountId(), "selection.review.act", idempotencyKey, req, SelReview.class, () -> {
                    ReviewView v = reviews.act(new ActCommand(
                            rid, req.adopt(), req.note(), req.title(), req.mainImageUrl(), p.accountId()));
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("adopt", req.adopt());
                    d.put("recommendation", v.aiRecommendation());
                    d.put("period", v.period());
                    d.put("offerId", String.valueOf(v.offerId()));
                    d.put("actionStatus", v.actionStatus());
                    if (v.pendingInboxItemId() != null) {
                        d.put("inboxItemId", String.valueOf(v.pendingInboxItemId()));
                    }
                    audit.record(new AuditApi.AuditRecordCommand(
                            null,
                            "ADMIN",
                            p.accountId(),
                            1L,
                            "SELECTION_REVIEW_ACT",
                            "SELECTION_REVIEW",
                            reviewId,
                            d,
                            null,
                            http.getRemoteAddr()));
                    return view(v);
                });
    }

    @Operation(operationId = "selectionAiStats", summary = "AI 采纳率与命中率（按月、按决策类型与建议，AI 与人工并排）与来源可信度")
    @GetMapping("/ai-stats")
    @RequirePermission(Permissions.SELECTION_READ)
    AiStatsView aiStats(@RequestParam(defaultValue = "6") int months) {
        return reviews.aiStats(months);
    }

    static SelReview view(ReviewView v) {
        return new SelReview(
                String.valueOf(v.reviewId()),
                String.valueOf(v.listingId()),
                String.valueOf(v.decisionId()),
                String.valueOf(v.offerId()),
                String.valueOf(v.productId()),
                v.title(),
                v.imageUrl(),
                v.period(),
                v.periodDays(),
                v.windowFrom(),
                v.windowTo(),
                v.bizDate(),
                v.metricsJson(),
                v.verdict(),
                v.aiStatus(),
                v.aiRecommendation(),
                v.aiRaw(),
                v.guardCode(),
                v.delistConditions(),
                v.reasons(),
                v.adjustments(),
                v.humanAction(),
                v.actionStatus(),
                v.actionResultJson(),
                v.actionNote(),
                v.actedBy() == null ? null : String.valueOf(v.actedBy()),
                v.actedAt(),
                v.outcomeLabel(),
                v.imageOptions(),
                v.createdAt(),
                v.pendingInboxItemId() == null ? null : String.valueOf(v.pendingInboxItemId()));
    }

    private static long id(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }
}
