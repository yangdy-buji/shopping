package com.yuanyuan.web.buyer.review;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.notification.api.NotificationPreferenceApi;
import com.yuanyuan.notification.api.PreferenceKey;
import com.yuanyuan.product.api.CustomerReviewApi;
import com.yuanyuan.product.api.CustomerReviewApi.ReviewSort;
import com.yuanyuan.product.api.CustomerReviewError;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.user.api.BuyerApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 买家评价（买家端 #4 商品详情的评价区、“我的评价 / 待评价”；迭代 5 切片 5B，变更 iteration-5 #51、#52）。
 * 公开：款级评价列表与评分汇总、邮件一键退出邀评；其余须登录。id 以字符串收发。
 * 写接口天然幂等：同一订单行重复提交同样内容不产生新版本；投票与举报每人每条一次。
 */
@Tag(name = "buyer-review")
@RestController
@RequestMapping("/api/buyer/v1")
class ReviewController {

    static final int MAX_SIZE = 50;

    private final CustomerReviewApi reviews;
    private final BuyerApi buyers;
    private final NotificationPreferenceApi preferences;
    private final BuyerOrderApi orders;

    ReviewController(
            CustomerReviewApi reviews, BuyerApi buyers, NotificationPreferenceApi preferences, BuyerOrderApi orders) {
        this.orders = orders;
        this.preferences = preferences;
        this.reviews = reviews;
        this.buyers = buyers;
    }

    // ---------------------------------------------------------------- DTO

    record ReviewItem(
            String reviewId,
            String productId,
            String nickname,
            boolean verifiedPurchase,
            boolean incentivized,
            String authorRelation,
            Integer rating,
            String content,
            List<String> images,
            String variantText,
            ReviewItem followUp,
            String sellerReply,
            Instant sellerRepliedAt,
            int helpfulCount,
            boolean edited,
            Instant publishedAt) {}

    record ReviewPage(List<ReviewItem> items, long total, int page, int size) {}

    record RatingSummaryView(
            String familyId, BigDecimal average, int count, Map<Integer, Integer> starCounts, int mediaCount) {}

    record PendingItem(
            String itemId,
            String orderNo,
            String productId,
            String familyId,
            String title,
            String variantText,
            String image,
            Instant expiresAt,
            String reviewedReviewId,
            boolean canFollowUp) {}

    record MyMedia(String key, String url, String status) {}

    record MyReview(
            String reviewId,
            boolean followUp,
            String itemId,
            String productId,
            String familyId,
            String title,
            String variantText,
            Integer rating,
            String content,
            String status,
            String rejectReason,
            List<MyMedia> images,
            boolean incentivized,
            Instant createdAt,
            Instant publishedAt) {}

    record MyReviewPage(List<MyReview> items, long total, int page, int size) {}

    record SubmitReviewRequest(String itemId, Integer rating, String content, List<String> imageKeys) {}

    record FollowUpRequest(String itemId, String content, List<String> imageKeys) {}

    record SubmitReviewResponse(String reviewId, String status, boolean updated) {}

    record ReportRequest(String reason) {}

    record UploadRequest(String contentType, Long contentLength) {}

    record UploadResponse(String key, String uploadUrl, Instant expiresAt, Map<String, String> headers) {}

    record InvitationSetting(boolean optedOut) {}

    record TokenOptOutRequest(String token) {}

    // ---------------------------------------------------------------- 公开

    @Operation(summary = "款级评价列表（已发布主评；sort = NEWEST | MOST_HELPFUL；star 1–5；productId 为“只看此规格”）")
    @GetMapping("/product-families/{familyId}/reviews")
    ResponseEntity<ReviewPage> list(
            @PathVariable String familyId,
            @RequestParam(required = false) String productId,
            @RequestParam(required = false) Integer star,
            @RequestParam(defaultValue = "false") boolean withMedia,
            @RequestParam(defaultValue = "NEWEST") String sort,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        ReviewSort s = "MOST_HELPFUL".equalsIgnoreCase(sort) ? ReviewSort.MOST_HELPFUL : ReviewSort.NEWEST;
        PageResult<CustomerReviewApi.ReviewView> r = reviews.listByFamily(
                new CustomerReviewApi.ReviewListQuery(
                        id(familyId),
                        productId == null || productId.isBlank() ? null : id(productId),
                        star,
                        withMedia,
                        s),
                new PageQuery(page, Math.min(size, MAX_SIZE)));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .body(new ReviewPage(
                        r.items().stream().map(ReviewController::item).toList(), r.total(), r.page(), r.size()));
    }

    @Operation(summary = "款级评分汇总（平均分保留一位小数、星级分布、评价数）")
    @GetMapping("/product-families/{familyId}/rating-summary")
    ResponseEntity<RatingSummaryView> summary(@PathVariable String familyId) {
        CustomerReviewApi.RatingSummary s = reviews.summary(id(familyId));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noCache())
                .body(new RatingSummaryView(
                        String.valueOf(s.familyId()), s.average(), s.count(), s.starCounts(), s.mediaCount()));
    }

    @Operation(summary = "邀评邮件的一键退出（签名令牌，免登录）")
    @PostMapping("/reviews/invitations/opt-out-by-token")
    InvitationSetting optOutByToken(@RequestBody TokenOptOutRequest req) {
        Long userId =
                req == null ? null : reviews.invitationOptOutUser(req.token()).orElse(null);
        if (userId == null) {
            throw new BizException(
                    CustomerReviewError.REVIEW_INPUT_INVALID,
                    MessageText.variant(CustomerReviewError.REVIEW_INPUT_INVALID, "optOutLink"));
        }
        preferences.update(userId, PreferenceKey.REVIEW_INVITATION_EMAIL, false, null);
        return new InvitationSetting(true);
    }

    // ---------------------------------------------------------------- 登录

    @Operation(summary = "待评价的订单行（已完成子单的商品行，90 天内；同款已评价的提交即更新原评价）")
    @BuyerOnly
    @GetMapping("/reviews/pending")
    ResponseEntity<List<PendingItem>> pending(HttpServletRequest http) {
        List<CustomerReviewApi.EligibleItemView> pending = reviews.pendingToReview(buyer(http));
        Set<String> deleted = orders.deletedOrderNos(
                buyer(http),
                pending.stream()
                        .map(CustomerReviewApi.EligibleItemView::orderNo)
                        .toList());
        List<PendingItem> items = pending.stream()
                .filter(e -> !deleted.contains(e.orderNo()))
                .map(e -> new PendingItem(
                        String.valueOf(e.itemId()),
                        e.orderNo(),
                        String.valueOf(e.productId()),
                        String.valueOf(e.familyId()),
                        e.title(),
                        e.variantText(),
                        e.image(),
                        e.expiresAt(),
                        e.reviewedReviewId() == null ? null : String.valueOf(e.reviewedReviewId()),
                        e.canFollowUp()))
                .toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(items);
    }

    @Operation(summary = "我的评价（含待审核与未通过）")
    @BuyerOnly
    @GetMapping("/reviews/mine")
    ResponseEntity<MyReviewPage> mine(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        PageResult<CustomerReviewApi.MyReviewView> r =
                reviews.myReviews(buyer(http), new PageQuery(page, Math.min(size, MAX_SIZE)));
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new MyReviewPage(
                        r.items().stream().map(ReviewController::mine).toList(), r.total(), r.page(), r.size()));
    }

    @Operation(summary = "提交评价（同款已有主评时更新原评价，更新后重新审核）")
    @BuyerOnly
    @PostMapping("/reviews")
    SubmitReviewResponse submit(@RequestBody SubmitReviewRequest req, HttpServletRequest http) {
        if (req == null || req.rating() == null) {
            throw invalid("rating");
        }
        long userId = buyer(http);
        requireOrderNotDeleted(userId, id(req.itemId()));
        String nickname = null;
        try {
            nickname = buyers.getBuyer(userId).nickname();
        } catch (RuntimeException e) {
            nickname = null;
        }
        CustomerReviewApi.SubmitResult r = reviews.submit(new CustomerReviewApi.SubmitReviewCommand(
                userId, id(req.itemId()), req.rating(), req.content(), req.imageKeys(), nickname));
        return new SubmitReviewResponse(String.valueOf(r.reviewId()), r.status().name(), r.updated());
    }

    @Operation(summary = "追评（每条主评一次）")
    @BuyerOnly
    @PostMapping("/reviews/follow-ups")
    SubmitReviewResponse followUp(@RequestBody FollowUpRequest req, HttpServletRequest http) {
        if (req == null) {
            throw invalid("content");
        }
        requireOrderNotDeleted(buyer(http), id(req.itemId()));
        CustomerReviewApi.SubmitResult r = reviews.followUp(
                new CustomerReviewApi.FollowUpCommand(buyer(http), id(req.itemId()), req.content(), req.imageKeys()));
        return new SubmitReviewResponse(String.valueOf(r.reviewId()), r.status().name(), r.updated());
    }

    @Operation(summary = "删除自己的评价（主评连同追评）")
    @BuyerOnly
    @DeleteMapping("/reviews/{reviewId}")
    ResponseEntity<Void> delete(@PathVariable String reviewId, HttpServletRequest http) {
        reviews.delete(buyer(http), id(reviewId));
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "有帮助（每人每条一次）")
    @BuyerOnly
    @PostMapping("/reviews/{reviewId}/helpful")
    ResponseEntity<Void> helpful(@PathVariable String reviewId, HttpServletRequest http) {
        reviews.markHelpful(buyer(http), id(reviewId));
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "举报评价（SPAM / OFFENSIVE / PERSONAL_INFO / NOT_ABOUT_PRODUCT / FAKE / OTHER）")
    @BuyerOnly
    @PostMapping("/reviews/{reviewId}/report")
    ResponseEntity<Void> report(
            @PathVariable String reviewId, @RequestBody ReportRequest req, HttpServletRequest http) {
        CustomerReviewApi.ReportReason reason;
        try {
            reason = CustomerReviewApi.ReportReason.valueOf(req == null || req.reason() == null ? "" : req.reason());
        } catch (IllegalArgumentException e) {
            throw invalid("reportReason");
        }
        reviews.report(buyer(http), id(reviewId), reason);
        return ResponseEntity.noContent().build();
    }

    @Operation(summary = "评价图片上传：签发预签名 PUT（JPEG / PNG / WebP，≤ 10MB，私有，审核通过后公开）")
    @BuyerOnly
    @PostMapping("/reviews/media-uploads")
    UploadResponse upload(@RequestBody UploadRequest req, HttpServletRequest http) {
        if (req == null || req.contentLength() == null) {
            throw invalid("unsupportedImage");
        }
        CustomerReviewApi.MediaUpload u =
                reviews.createMediaUpload(buyer(http), req.contentType(), req.contentLength());
        return new UploadResponse(u.key(), u.uploadUrl(), u.expiresAt(), u.headers());
    }

    @Operation(summary = "邀评邮件设置")
    @BuyerOnly
    @GetMapping("/reviews/invitations")
    InvitationSetting invitations(HttpServletRequest http) {
        return new InvitationSetting(!preferences.isOptedIn(buyer(http), PreferenceKey.REVIEW_INVITATION_EMAIL));
    }

    @Operation(summary = "不再邀请评价")
    @BuyerOnly
    @PostMapping("/reviews/invitations/opt-out")
    InvitationSetting optOut(HttpServletRequest http) {
        preferences.update(buyer(http), PreferenceKey.REVIEW_INVITATION_EMAIL, false, null);
        return new InvitationSetting(true);
    }

    // ---------------------------------------------------------------- 工具

    /** 买家删除的订单不能再评价或追评（iteration-5 #1057）；不在可评价列表里的行交给评价模块判定。 */
    private void requireOrderNotDeleted(long userId, long itemId) {
        reviews.pendingToReview(userId).stream()
                .filter(e -> e.itemId() == itemId)
                .findFirst()
                .ifPresent(e -> orders.requireNotDeleted(userId, e.orderNo()));
    }

    static ReviewItem item(CustomerReviewApi.ReviewView v) {
        return new ReviewItem(
                String.valueOf(v.reviewId()),
                String.valueOf(v.productId()),
                v.maskedNickname(),
                v.verifiedPurchase(),
                v.incentivized(),
                v.authorRelation() == null ? null : v.authorRelation().name(),
                v.rating(),
                v.content(),
                v.mediaUrls(),
                v.variantText(),
                v.followUp() == null ? null : item(v.followUp()),
                v.sellerReply() == null ? null : v.sellerReply().content(),
                v.sellerReply() == null ? null : v.sellerReply().repliedAt(),
                v.helpfulCount(),
                v.edited(),
                v.publishedAt());
    }

    static MyReview mine(CustomerReviewApi.MyReviewView v) {
        return new MyReview(
                String.valueOf(v.reviewId()),
                v.seq() == 1,
                String.valueOf(v.itemId()),
                String.valueOf(v.productId()),
                String.valueOf(v.familyId()),
                v.title(),
                v.variantText(),
                v.rating(),
                v.content(),
                v.status().name(),
                v.rejectReason(),
                v.media().stream()
                        .map(m -> new MyMedia(m.key(), m.url(), m.status()))
                        .toList(),
                v.incentivized(),
                v.createdAt(),
                v.publishedAt());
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

    private static long buyer(HttpServletRequest http) {
        return Auth.buyer(http).accountId();
    }
}
