package com.yuanyuan.web.admin.review;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.product.api.CustomerReviewApi.AuthorRelation;
import com.yuanyuan.product.api.CustomerReviewApi.ReviewStatus;
import com.yuanyuan.product.api.CustomerReviewError;
import com.yuanyuan.product.api.CustomerReviewModerationApi;
import com.yuanyuan.product.api.CustomerReviewModerationApi.AdminReviewDetail;
import com.yuanyuan.product.api.CustomerReviewModerationApi.AdminReviewView;
import com.yuanyuan.product.api.CustomerReviewModerationApi.ModerationTaskView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“评价管理”（迭代 5 切片 5B，变更 iteration-5 #53）：审核队列、全部评价、详情（图片签名地址、历史版本、审核留痕、举报）、
 * 人工审核（review:moderate，标准与星级无关，按公开的不通过原因）、作者身份标注（员工 / 关联方须披露）、商家回复（review:reply，
 * 自营 sellerId = 1；商家不能删除或隐藏评价）。写操作与 AuditApi 同一事务（review:*）。DTO 以 Cr 前缀命名，避免与商品审核重名。
 */
@Tag(name = "admin-customer-review")
@RestController
@RequestMapping("/api/admin/v1/customer-reviews")
class CustomerReviewAdminController {

    static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final CustomerReviewModerationApi moderation;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    CustomerReviewAdminController(CustomerReviewModerationApi moderation, AuditApi audit, TransactionTemplate tx) {
        this.moderation = moderation;
        this.audit = audit;
        this.tx = tx;
    }

    record CrTask(
            String reviewId,
            boolean followUp,
            String productId,
            String familyId,
            String title,
            Integer rating,
            String content,
            String status,
            List<String> ruleCodes,
            int reportCount,
            int pendingImageCount,
            Instant createdAt) {}

    record CrReview(
            String reviewId,
            boolean followUp,
            String userId,
            String productId,
            String familyId,
            String title,
            String variantText,
            String nickname,
            Integer rating,
            String content,
            String status,
            String rejectReason,
            boolean incentivized,
            String authorRelation,
            int helpfulCount,
            boolean hasImages,
            String reply,
            Instant createdAt,
            Instant publishedAt) {}

    record CrImage(String imageId, String status, String url) {}

    record CrRevision(Integer rating, String content, String itemId, Instant createdAt) {}

    record CrModeration(
            String stage,
            String result,
            List<String> ruleCodes,
            String reasonCode,
            String operatorId,
            Instant createdAt) {}

    record CrReport(String reason, String status, Instant createdAt) {}

    record CrDetail(
            CrReview review,
            String orderNo,
            String incentiveSource,
            CrReview followUp,
            List<CrImage> images,
            List<CrRevision> revisions,
            List<CrModeration> moderations,
            List<CrReport> reports) {}

    record CrDecisionRequest(Boolean pass, String reasonCode, List<String> rejectedImageIds) {}

    record CrRelationRequest(String relation) {}

    record CrReplyRequest(String content) {}

    record CrRejectReasons(List<String> reasons) {}

    @Operation(summary = "审核队列（待审核评价、待审核图片、有未处理举报的评价；先到先审）")
    @RequirePermission(Permissions.REVIEW_MODERATE)
    @GetMapping("/queue")
    PageResult<CrTask> queue(@RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return moderation.queue(new PageQuery(page, size)).map(CustomerReviewAdminController::task);
    }

    @Operation(summary = "全部评价（status、star、replied、familyId、productId 筛选）")
    @RequirePermission({Permissions.REVIEW_MODERATE, Permissions.REVIEW_REPLY})
    @GetMapping
    PageResult<CrReview> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Integer star,
            @RequestParam(required = false) Boolean replied,
            @RequestParam(required = false) String familyId,
            @RequestParam(required = false) String productId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        ReviewStatus st;
        try {
            st = status == null || status.isBlank() ? null : ReviewStatus.valueOf(status);
        } catch (IllegalArgumentException e) {
            throw invalid("status");
        }
        return moderation
                .list(
                        new CustomerReviewModerationApi.AdminReviewQuery(
                                null, st, star, replied, optId(familyId), optId(productId)),
                        new PageQuery(page, size))
                .map(CustomerReviewAdminController::review);
    }

    @Operation(summary = "不通过原因（公开的评价规则，与星级无关）")
    @RequirePermission({Permissions.REVIEW_MODERATE, Permissions.REVIEW_REPLY})
    @GetMapping("/reject-reasons")
    CrRejectReasons reasons() {
        return new CrRejectReasons(CustomerReviewModerationApi.REJECT_REASONS);
    }

    @Operation(summary = "评价详情（待审核图片为 10 分钟签名地址）")
    @RequirePermission({Permissions.REVIEW_MODERATE, Permissions.REVIEW_REPLY})
    @GetMapping("/{reviewId}")
    CrDetail detail(@PathVariable String reviewId) {
        AdminReviewDetail d = moderation.detail(id(reviewId));
        return new CrDetail(
                review(d.review()),
                d.orderNo(),
                d.incentiveSource(),
                d.followUp() == null ? null : review(d.followUp()),
                d.media().stream()
                        .map(m -> new CrImage(String.valueOf(m.mediaId()), m.status(), m.url()))
                        .toList(),
                d.revisions().stream()
                        .map(r -> new CrRevision(r.rating(), r.content(), String.valueOf(r.itemId()), r.createdAt()))
                        .toList(),
                d.moderations().stream()
                        .map(m -> new CrModeration(
                                m.stage(),
                                m.result(),
                                m.ruleCodes(),
                                m.reasonCode(),
                                m.operatorId() == null ? null : String.valueOf(m.operatorId()),
                                m.createdAt()))
                        .toList(),
                d.reports().stream()
                        .map(r -> new CrReport(r.reason(), r.status(), r.createdAt()))
                        .toList());
    }

    @Operation(summary = "人工审核：通过（可逐张驳回图片）或不通过（须选原因）")
    @RequirePermission(Permissions.REVIEW_MODERATE)
    @PostMapping("/{reviewId}/decision")
    CrDetail decide(@PathVariable String reviewId, @RequestBody CrDecisionRequest req, HttpServletRequest http) {
        long rid = id(reviewId);
        if (req == null || req.pass() == null) {
            throw invalid("rejectReason");
        }
        List<Long> rejected = req.rejectedImageIds() == null
                ? List.of()
                : req.rejectedImageIds().stream()
                        .map(CustomerReviewAdminController::id)
                        .toList();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("pass", req.pass());
        detail.put("reasonCode", req.reasonCode());
        detail.put("rejectedImages", rejected.size());
        audited(
                http,
                "review:moderate",
                rid,
                detail,
                () -> moderation.decide(new CustomerReviewModerationApi.DecideCommand(
                        rid,
                        req.pass(),
                        req.reasonCode(),
                        rejected,
                        Auth.admin(http).accountId())));
        return detail(reviewId);
    }

    @Operation(summary = "标注作者身份（BUYER / EMPLOYEE / AFFILIATE；员工与关联方须披露）")
    @RequirePermission(Permissions.REVIEW_MODERATE)
    @PostMapping("/{reviewId}/author-relation")
    CrDetail relation(@PathVariable String reviewId, @RequestBody CrRelationRequest req, HttpServletRequest http) {
        long rid = id(reviewId);
        AuthorRelation r;
        try {
            r = AuthorRelation.valueOf(req == null || req.relation() == null ? "" : req.relation());
        } catch (IllegalArgumentException e) {
            throw invalid("authorRelation");
        }
        audited(
                http,
                "review:author-relation",
                rid,
                Map.of("relation", r.name()),
                () -> moderation.setAuthorRelation(rid, r, Auth.admin(http).accountId()));
        return detail(reviewId);
    }

    @Operation(summary = "商家回复（每条评价一条，可修改；只能回复已发布的主评）")
    @RequirePermission(Permissions.REVIEW_REPLY)
    @PostMapping("/{reviewId}/reply")
    CrDetail reply(@PathVariable String reviewId, @RequestBody CrReplyRequest req, HttpServletRequest http) {
        long rid = id(reviewId);
        String content = req == null ? null : req.content();
        audited(
                http,
                "review:reply",
                rid,
                Map.of("length", content == null ? 0 : content.length()),
                () -> moderation.reply(SELLER, rid, content, Auth.admin(http).accountId()));
        return detail(reviewId);
    }

    // ---------------------------------------------------------------- 工具

    private void audited(
            HttpServletRequest http, String action, long reviewId, Map<String, Object> detail, Runnable work) {
        long operator = Auth.admin(http).accountId();
        tx.executeWithoutResult(st -> {
            work.run();
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    operator,
                    SELLER,
                    action,
                    "CUSTOMER_REVIEW",
                    String.valueOf(reviewId),
                    detail,
                    null,
                    http.getRemoteAddr()));
        });
    }

    static CrTask task(ModerationTaskView t) {
        return new CrTask(
                String.valueOf(t.reviewId()),
                t.seq() == 1,
                String.valueOf(t.productId()),
                String.valueOf(t.familyId()),
                t.title(),
                t.rating(),
                t.content(),
                t.status().name(),
                t.ruleCodes(),
                t.reportCount(),
                t.pendingMediaCount(),
                t.createdAt());
    }

    static CrReview review(AdminReviewView v) {
        return new CrReview(
                String.valueOf(v.reviewId()),
                v.seq() == 1,
                String.valueOf(v.userId()),
                String.valueOf(v.productId()),
                String.valueOf(v.familyId()),
                v.title(),
                v.variantText(),
                v.authorName(),
                v.rating(),
                v.content(),
                v.status().name(),
                v.rejectReason(),
                v.incentivized(),
                v.authorRelation().name(),
                v.helpfulCount(),
                v.hasMedia(),
                v.reply(),
                v.createdAt(),
                v.publishedAt());
    }

    static Long optId(String s) {
        return s == null || s.isBlank() ? null : id(s);
    }

    static long id(String s) {
        try {
            return Long.parseLong(s == null ? "" : s.trim());
        } catch (NumberFormatException e) {
            throw invalid("id");
        }
    }

    static BizException invalid(String variant) {
        return new BizException(
                CustomerReviewError.REVIEW_INPUT_INVALID,
                MessageText.variant(CustomerReviewError.REVIEW_INPUT_INVALID, variant));
    }
}
