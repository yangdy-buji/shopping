package com.yuanyuan.web.admin.product;

import static com.yuanyuan.web.admin.product.ProductAdminSupport.id;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.ids;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.optId;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.strs;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.product.api.BrandAuthStatus;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.ContentReviewStatus;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.SubmissionStatus;
import com.yuanyuan.product.api.SubmissionType;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.product.OfferAdminController.OfferItem;
import com.yuanyuan.web.admin.product.ProductAdminSupport.BatchResponse;
import com.yuanyuan.web.admin.product.ProductAdminSupport.OfferIdsRequest;
import com.yuanyuan.web.admin.product.ProductLibraryDtos.SubmissionItem;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 商品审核（管理后台 #18 产品库与审核）：新产品与修改建议、offer 内容审核、品牌授权审核、封禁与解封。 */
@Tag(name = "admin-product-review")
@RestController
@RequestMapping("/api/admin/v1/product-reviews")
class ProductReviewController {

    private final CatalogAdminApi catalog;
    private final ProductAdminSupport support;
    private final AdminTexts texts;
    private final MerchantApi merchants;

    ProductReviewController(
            CatalogAdminApi catalog, ProductAdminSupport support, AdminTexts texts, MerchantApi merchants) {
        this.catalog = catalog;
        this.support = support;
        this.texts = texts;
        this.merchants = merchants;
    }

    record ReviewRequest(boolean approve, String note, String mergeIntoProductId) {}

    record ReviewResponse(String submissionId, SubmissionStatus status, String productId, List<String> boundOfferIds) {}

    @Operation(summary = "产品提交审核队列（先进先出）")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @GetMapping("/submissions")
    PageResult<SubmissionItem> submissions(
            @RequestParam(required = false) SubmissionStatus status,
            @RequestParam(required = false) SubmissionType type,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        Map<Long, String> names = new HashMap<>();
        return catalog.listSubmissions(
                        new CatalogAdminApi.SubmissionQuery(status, type, null), new PageQuery(page, size))
                .map(s -> SubmissionItem.of(s, names.computeIfAbsent(s.sellerId(), this::sellerName)));
    }

    @Operation(summary = "提交详情")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @GetMapping("/submissions/{submissionId}")
    SubmissionItem submission(@PathVariable String submissionId) {
        CatalogAdminApi.SubmissionView s = catalog.getSubmission(id(submissionId));
        return SubmissionItem.of(s, sellerName(s.sellerId()));
    }

    private String sellerName(long sellerId) {
        try {
            return merchants.getSeller(sellerId).name();
        } catch (BizException e) {
            return "";
        }
    }

    @Operation(summary = "审核提交：通过则建品（或合并到已有产品）并回填关联 offer；驳回须填原因")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @PostMapping("/submissions/{submissionId}/review")
    ReviewResponse review(@PathVariable String submissionId, @RequestBody ReviewRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        Map<String, Object> detail = new HashMap<>();
        detail.put("approve", req.approve());
        if (req.note() != null) {
            detail.put("note", req.note());
        }
        CatalogAdminApi.ReviewResult r = support.audited(
                http,
                "product:submission:review",
                "PRODUCT_SUBMISSION",
                x -> submissionId,
                detail,
                () -> catalog.reviewSubmission(new CatalogAdminApi.ReviewSubmissionCommand(
                        id(submissionId), req.approve(), req.note(), optId(req.mergeIntoProductId()), op)));
        return new ReviewResponse(
                String.valueOf(r.submissionId()),
                r.status(),
                r.productId() == null ? null : String.valueOf(r.productId()),
                strs(r.boundOfferIds()));
    }

    @Operation(summary = "全部商家的 offer（内容审核队列、巡检）")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @GetMapping("/offers")
    PageResult<OfferItem> offers(
            @RequestParam(required = false) OfferStatus status,
            @RequestParam(required = false) ContentReviewStatus contentReviewStatus,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return catalog.searchAllOffers(
                        new CatalogAdminApi.OfferQuery(status, contentReviewStatus, null, null, keyword, null),
                        new PageQuery(page, size))
                .map(OfferItem::of);
    }

    @Operation(summary = "offer 内容审核（通过后按 publish_intent 自动上架）")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @PostMapping("/offers/{offerId}/content-review")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reviewContent(@PathVariable String offerId, @RequestBody ReviewRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        support.audited(
                http,
                "product:offer:content-review",
                "OFFER",
                offerId,
                Map.of("approve", req.approve()),
                () -> catalog.reviewOfferContent(id(offerId), req.approve(), req.note(), op));
    }

    @Operation(summary = "封禁 offer（运营强制下架并锁定）")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @PostMapping("/offers/ban")
    BatchResponse ban(@RequestBody OfferIdsRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        return texts.batch(support.audited(
                http,
                "product:offer:ban",
                "OFFER",
                r -> String.join(",", req.offerIds()),
                Map.of("reason", String.valueOf(req.reason())),
                () -> catalog.banOffers(ids(req.offerIds()), req.reason(), op)));
    }

    @Operation(summary = "解封 offer（回到已下架）")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @PostMapping("/offers/unban")
    BatchResponse unban(@RequestBody OfferIdsRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        return texts.batch(support.audited(
                http,
                "product:offer:unban",
                "OFFER",
                r -> String.join(",", req.offerIds()),
                Map.of(),
                () -> catalog.unbanOffers(ids(req.offerIds()), op)));
    }

    record BrandAuthItem(
            String authId,
            String sellerId,
            String brandId,
            String brandName,
            String authType,
            List<String> evidence,
            LocalDate validTo,
            BrandAuthStatus status,
            String reviewNote,
            Instant createdAt) {}

    @Operation(summary = "品牌授权列表（到期按读时判定显示 EXPIRED）")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @GetMapping("/brand-authorizations")
    PageResult<BrandAuthItem> brandAuthorizations(
            @RequestParam(required = false) BrandAuthStatus status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return catalog.listBrandAuthorizations(status, new PageQuery(page, size))
                .map(a -> new BrandAuthItem(
                        String.valueOf(a.authId()),
                        String.valueOf(a.sellerId()),
                        String.valueOf(a.brandId()),
                        a.brandName(),
                        a.authType(),
                        a.evidence(),
                        a.validTo(),
                        a.status(),
                        a.reviewNote(),
                        a.createdAt()));
    }

    @Operation(summary = "审核品牌授权")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @PostMapping("/brand-authorizations/{authId}/review")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void reviewBrandAuthorization(
            @PathVariable String authId, @RequestBody ReviewRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        support.audited(
                http,
                "product:brand-auth:review",
                "BRAND_AUTHORIZATION",
                authId,
                Map.of("approve", req.approve()),
                () -> catalog.reviewBrandAuthorization(id(authId), req.approve(), req.note(), op));
    }
}
