package com.yuanyuan.web.admin.listing;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.product.api.ListingProtocolAdminApi;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.api.ListingProtocolApi.Issue;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionStatus;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“发品 / 提交记录”（权限 listing:submission）：全部发品协议提交（站内助手、开放接口、MCP、导入），每版原文与按字段或章节定位的问题；
 * 驳回与通过归“产品库与审核”（product:review）。另提供与开放接口同一校验器的 validate，供商品表单复用。
 */
@Tag(name = "admin-listing")
@RestController
@RequestMapping("/api/admin/v1/listing")
class ListingSubmissionAdminController {

    private final ListingProtocolAdminApi admin;
    private final ListingProtocolApi protocol;

    ListingSubmissionAdminController(ListingProtocolAdminApi admin, ListingProtocolApi protocol) {
        this.admin = admin;
        this.protocol = protocol;
    }

    record ListingChannelItem(
            ClientType clientType,
            String total,
            String validationFailed,
            String inReview,
            String approved,
            String rejected,
            Double passRate,
            Long avgReviewMinutes) {}

    record ListingIssueItem(String code, String severity, String hits) {}

    record ListingMetricsResponse(int days, List<ListingChannelItem> channels, List<ListingIssueItem> topIssues) {}

    @Operation(operationId = "listingMetrics", summary = "发品指标与规则命中（商品巡检）")
    @RequirePermission({Permissions.LISTING_SUBMISSION, Permissions.PRODUCT_REVIEW})
    @GetMapping("/metrics")
    ListingMetricsResponse metrics(@RequestParam(defaultValue = "30") int days) {
        ListingProtocolAdminApi.ListingMetricsView v = admin.metrics(days);
        return new ListingMetricsResponse(
                v.days(),
                v.channels().stream()
                        .map(c -> new ListingChannelItem(
                                c.clientType(),
                                String.valueOf(c.total()),
                                String.valueOf(c.validationFailed()),
                                String.valueOf(c.inReview()),
                                String.valueOf(c.approved()),
                                String.valueOf(c.rejected()),
                                c.passRate() == null ? null : c.passRate().doubleValue(),
                                c.avgReviewMinutes()))
                        .toList(),
                v.topIssues().stream()
                        .map(i -> new ListingIssueItem(i.code(), i.severity(), String.valueOf(i.hits())))
                        .toList());
    }

    record ListingOfferItem(
            String sellerSku, String offerId, String productId, String matchResult, String offerStatus) {}

    record ListingSubmissionItem(
            String submissionNo,
            String externalRef,
            int revision,
            String categoryId,
            SubmissionStatus status,
            ClientType clientType,
            boolean publishIntent,
            int errorCount,
            int warningCount,
            List<Issue> issues,
            List<ListingOfferItem> offers,
            Instant createdAt,
            Instant reviewedAt) {}

    record ListingSubmissionDetailView(
            ListingSubmissionItem submission,
            String sellerId,
            String specVersion,
            String categorySpecEtag,
            String contentSha256,
            String markdown,
            String clientId,
            String productSubmissionId,
            Instant reviewDeadlineAt) {}

    record ListingRejectRequest(List<Issue> issues) {}

    record ListingValidateRequest(@NotBlank String markdown) {}

    record ListingValidationView(boolean passed, String specVersion, List<Issue> issues) {}

    @Operation(summary = "发品提交记录列表")
    @RequirePermission({Permissions.LISTING_SUBMISSION, Permissions.PRODUCT_REVIEW})
    @GetMapping("/submissions")
    PageResult<ListingSubmissionItem> list(
            @RequestParam(required = false) String submissionNo,
            @RequestParam(required = false) String externalRef,
            @RequestParam(required = false) SubmissionStatus status,
            @RequestParam(required = false) ClientType clientType,
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "false") boolean overdue,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return admin.list(
                        new ListingProtocolAdminApi.AdminSubmissionQuery(
                                null,
                                blankToNull(submissionNo),
                                blankToNull(externalRef),
                                status,
                                clientType,
                                categoryId == null || categoryId.isBlank() ? null : parse(categoryId),
                                from,
                                to,
                                overdue),
                        new PageQuery(page, size))
                .map(ListingSubmissionAdminController::item);
    }

    @Operation(summary = "提交详情（含 Markdown 原文）")
    @RequirePermission({Permissions.LISTING_SUBMISSION, Permissions.PRODUCT_REVIEW})
    @GetMapping("/submissions/{submissionNo}")
    ListingSubmissionDetailView get(@PathVariable String submissionNo) {
        ListingProtocolAdminApi.SubmissionDetail d = admin.get(submissionNo);
        return new ListingSubmissionDetailView(
                item(d.submission()),
                String.valueOf(d.sellerId()),
                d.specVersion(),
                d.categorySpecEtag(),
                d.contentSha256(),
                d.markdown(),
                d.clientId(),
                d.productSubmissionId() == null ? null : String.valueOf(d.productSubmissionId()),
                d.reviewDeadlineAt());
    }

    @Operation(summary = "驳回（须按字段或章节标注 Issue）")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @PostMapping("/submissions/{submissionNo}/reject")
    ListingSubmissionItem reject(
            @PathVariable String submissionNo, @RequestBody ListingRejectRequest req, HttpServletRequest http) {
        return item(admin.reject(submissionNo, Auth.admin(http).accountId(), req.issues()));
    }

    @Operation(summary = "通过（仅全部命中产品库、没有产品提交的发品）")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @PostMapping("/submissions/{submissionNo}/approve")
    ListingSubmissionItem approve(@PathVariable String submissionNo, HttpServletRequest http) {
        return item(admin.approve(submissionNo, Auth.admin(http).accountId()));
    }

    @Operation(summary = "校验 Listing Markdown（与开放接口同一校验器，dryRun；供商品表单复用）")
    @RequirePermission({Permissions.LISTING_SUBMISSION, Permissions.PRODUCT_OFFER})
    @PostMapping("/validate")
    ListingValidationView validate(@RequestBody ListingValidateRequest req, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        ListingProtocolApi.ValidationResult r = protocol.validate(
                new ListingProtocolApi.ListingCaller(
                        p.sellerId() == null ? 1L : p.sellerId(),
                        ClientType.WORKBENCH,
                        "workbench",
                        Set.of(ListingProtocolApi.SCOPE_WRITE),
                        p.accountId(),
                        null),
                req.markdown());
        return new ListingValidationView(r.passed(), r.specVersion(), r.issues());
    }

    static ListingSubmissionItem item(ListingProtocolApi.SubmissionView v) {
        return new ListingSubmissionItem(
                v.submissionNo(),
                v.externalRef(),
                v.revision(),
                String.valueOf(v.categoryId()),
                v.status(),
                v.clientType(),
                v.publishIntent(),
                v.errorCount(),
                v.warningCount(),
                v.issues(),
                v.offers().stream()
                        .map(o -> new ListingOfferItem(
                                o.sellerSku(),
                                String.valueOf(o.offerId()),
                                o.productId() == null ? null : String.valueOf(o.productId()),
                                o.matchResult(),
                                o.offerStatus()))
                        .toList(),
                v.createdAt(),
                v.reviewedAt());
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static long parse(String id) {
        try {
            return Long.parseLong(id.trim());
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.categoryIdMustBeANumber"));
        }
    }
}
