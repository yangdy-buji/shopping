package com.yuanyuan.product.application.listing;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.events.product.ListingSubmissionApproved;
import com.yuanyuan.events.product.ListingSubmissionRejected;
import com.yuanyuan.product.api.ListingError;
import com.yuanyuan.product.api.ListingProtocolAdminApi;
import com.yuanyuan.product.api.ListingProtocolApi.Issue;
import com.yuanyuan.product.api.ListingProtocolApi.IssueSeverity;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionStatus;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionView;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.application.catalog.SubmissionService;
import com.yuanyuan.product.domain.listing.IssueCode;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionRow;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 运营侧：提交记录列表与详情、驳回（按字段或章节标注）与通过；产品审核结果经 {@link ListingReviewListener} 回写。 */
@Service
class ListingAdminService implements ListingProtocolAdminApi {

    private final ListingSubmissions store;
    private final ListingConverter converter;
    private final ApplicationEventPublisher events;
    private final com.yuanyuan.product.infrastructure.listing.ListingSubmissionMapper submissions;
    private final java.time.Clock clock;
    private final org.springframework.beans.factory.ObjectProvider<com.yuanyuan.common.config.SysConfig> config;

    ListingAdminService(
            ListingSubmissions store,
            ListingConverter converter,
            ApplicationEventPublisher events,
            com.yuanyuan.product.infrastructure.listing.ListingSubmissionMapper submissions,
            java.time.Clock clock,
            org.springframework.beans.factory.ObjectProvider<com.yuanyuan.common.config.SysConfig> config) {
        this.store = store;
        this.converter = converter;
        this.events = events;
        this.submissions = submissions;
        this.clock = clock;
        this.config = config;
    }

    @Override
    public ListingMetricsView metrics(int days) {
        int window = Math.clamp(days, 1, 366);
        java.time.LocalDateTime since = java.time.LocalDateTime.ofInstant(
                clock.instant().minus(java.time.Duration.ofDays(window)), java.time.ZoneOffset.UTC);
        return new ListingMetricsView(
                window,
                submissions.statsByClient(since).stream()
                        .map(c -> {
                            long decided = c.approved + c.rejected;
                            return new ListingChannelMetrics(
                                    com.yuanyuan.product.api.ListingProtocolApi.ClientType.valueOf(c.clientType),
                                    c.total,
                                    c.validationFailed,
                                    c.inReview,
                                    c.approved,
                                    c.rejected,
                                    decided == 0
                                            ? null
                                            : java.math.BigDecimal.valueOf(c.approved)
                                                    .divide(
                                                            java.math.BigDecimal.valueOf(decided),
                                                            3,
                                                            java.math.RoundingMode.HALF_UP),
                                    c.avgReviewMinutes);
                        })
                        .toList(),
                submissions.topIssues(since, 20).stream()
                        .map(i -> new ListingIssueHit(i.code, i.severity, i.hits))
                        .toList());
    }

    @Override
    public PageResult<SubmissionView> list(AdminSubmissionQuery q, PageQuery page) {
        return store.page(
                w -> {
                    if (q == null) {
                        return;
                    }
                    w.eq(q.sellerId() != null, "seller_id", q.sellerId())
                            .eq(q.submissionNo() != null, "submission_no", q.submissionNo())
                            .eq(q.externalRef() != null, "external_ref", q.externalRef())
                            .eq(
                                    q.status() != null,
                                    "status",
                                    q.status() == null ? null : q.status().name())
                            .eq(
                                    q.clientType() != null,
                                    "client_type",
                                    q.clientType() == null
                                            ? null
                                            : q.clientType().name())
                            .eq(q.categoryId() != null, "category_id", q.categoryId())
                            .ge(q.from() != null, "created_at", ListingSubmissions.utc(q.from()))
                            .lt(q.to() != null, "created_at", ListingSubmissions.utc(q.to()))
                            .eq(q.overdue(), "status", SubmissionStatus.IN_REVIEW.name())
                            .le(q.overdue(), "review_deadline_at", store.now());
                },
                page);
    }

    @Override
    public SubmissionDetail get(String submissionNo) {
        ListingSubmissionRow r = store.require(submissionNo);
        return new SubmissionDetail(
                store.view(r),
                r.sellerId,
                r.specVersion,
                r.categorySpecEtag,
                r.contentSha256,
                r.content,
                r.clientId,
                r.operatorId,
                r.productSubmissionId,
                r.reviewDeadlineAt == null ? null : r.reviewDeadlineAt.toInstant(ZoneOffset.UTC));
    }

    /**
     * 审核驳回发品提交（须在审核中）：驳回意见至少一条，且每条都定位到字段、问题码已知；意见一律按 ERROR 与已有问题合并保存，提交记为 REJECTED，
     * 同步驳回对应的产品提交（备注最长 500 字），并发 ListingSubmissionRejected。
     */
    @Override
    @Transactional
    public SubmissionView reject(String submissionNo, long reviewerId, List<Issue> issues) {
        List<Issue> located = issues == null
                ? List.of()
                : issues.stream().filter(ListingAdminService::located).toList();
        if (located.isEmpty() || located.size() != issues.size()) {
            throw new BizException(ListingError.LISTING_REJECT_ISSUES_REQUIRED);
        }
        List<String> known = Arrays.stream(IssueCode.values()).map(Enum::name).toList();
        for (Issue i : located) {
            if (!known.contains(i.code())) {
                throw new BizException(
                        ListingError.LISTING_REJECT_ISSUES_REQUIRED,
                        MessageText.variant(
                                ListingError.LISTING_REJECT_ISSUES_REQUIRED,
                                "unknownIssueCode",
                                String.valueOf(i.code())));
            }
        }
        ListingSubmissionRow r = store.require(submissionNo);
        if (!SubmissionStatus.IN_REVIEW.name().equals(r.status)) {
            throw new BizException(
                    ListingError.LISTING_ILLEGAL_STATE,
                    MessageText.variant(ListingError.LISTING_ILLEGAL_STATE, "rejectNotInReview"));
        }
        List<Issue> all = new ArrayList<>(store.issues(r));
        // 审核意见一律按 ERROR 记录，与同步层的问题合并保存
        located.forEach(i -> all.add(
                new Issue(i.code(), IssueSeverity.ERROR, i.location(), i.message(), i.expected(), i.suggestion())));
        int errors = (int)
                all.stream().filter(i -> i.severity() == IssueSeverity.ERROR).count();
        LocalDateTime now = store.now();
        store.transition(
                r,
                SubmissionStatus.IN_REVIEW,
                SubmissionStatus.REJECTED,
                u -> u.set("issues", store.issuesJson(all))
                        .set("error_count", errors)
                        .set("warning_count", all.size() - errors)
                        .set("reviewed_at", now)
                        .set("reviewer_id", reviewerId));
        r.issues = store.issuesJson(all);
        r.errorCount = errors;
        r.warningCount = all.size() - errors;
        r.reviewedAt = now;
        String note = located.stream().map(i -> i.code() + ": " + i.message()).collect(Collectors.joining("; "));
        converter.reject(
                r.sellerId,
                r.submissionNo,
                r.productSubmissionId,
                reviewerId,
                note.length() > 500 ? note.substring(0, 500) : note);
        events.publishEvent(new ListingSubmissionRejected(
                DomainEvent.newEventId(),
                r.submissionNo,
                store.nowInstant(),
                r.submissionNo,
                r.sellerId,
                r.externalRef,
                r.revision,
                r.clientType,
                located.size(),
                BizCoded.NONE));
        return store.view(r);
    }

    private static boolean located(Issue i) {
        if (i == null
                || i.code() == null
                || i.location() == null
                || i.location().kind() == null
                || i.message() == null
                || i.message().isBlank()) {
            return false;
        }
        boolean hasPath = i.location().path() != null && !i.location().path().isBlank();
        boolean hasSection =
                i.location().section() != null && !i.location().section().isBlank();
        return hasPath || hasSection;
    }

    @Override
    @Transactional
    public SubmissionView approve(String submissionNo, long reviewerId) {
        ListingSubmissionRow r = store.require(submissionNo);
        if (!SubmissionStatus.IN_REVIEW.name().equals(r.status)) {
            throw new BizException(
                    ListingError.LISTING_ILLEGAL_STATE,
                    MessageText.variant(ListingError.LISTING_ILLEGAL_STATE, "approveNotInReview"));
        }
        if (r.productSubmissionId != null) {
            throw new BizException(
                    ListingError.LISTING_ILLEGAL_STATE,
                    MessageText.variant(ListingError.LISTING_ILLEGAL_STATE, "approveNewProduct"));
        }
        if (SubmissionService.selfReview(r.operatorId, reviewerId, requireDifferentReviewer())) {
            // 「审核须另一人」同样作用于发品协议（平台 SPI X3-2）：站内员工提交的发品，提交人不能本人通过；外部接口提交（无 operatorId）不受限
            throw new BizException(ProductError.PRODUCT_SELF_REVIEW);
        }
        markApproved(r, reviewerId);
        return store.view(r);
    }

    private boolean requireDifferentReviewer() {
        com.yuanyuan.common.config.SysConfig c = config.getIfAvailable();
        return c != null && c.getBoolean(SubmissionService.REQUIRE_DIFFERENT_REVIEWER, false);
    }

    /** 置 APPROVED 并发 ListingSubmissionApproved（运营通过或产品审核通过）。 */
    void markApproved(ListingSubmissionRow r, Long reviewerId) {
        LocalDateTime now = store.now();
        store.transition(r, SubmissionStatus.IN_REVIEW, SubmissionStatus.APPROVED, u -> {
            u.set("reviewed_at", now);
            if (reviewerId != null) {
                u.set("reviewer_id", reviewerId);
            }
        });
        r.reviewedAt = now;
        List<Long> offerIds =
                store.offersOf(r.submissionNo).stream().map(o -> o.offerId).toList();
        // 命中产品库但未走快速通道的 offer：发品审核通过即内容审核通过（否则永远满足不了上架前置条件）
        converter.approve(r.sellerId, r.submissionNo, offerIds, reviewerId);
        events.publishEvent(new ListingSubmissionApproved(
                DomainEvent.newEventId(),
                r.submissionNo,
                store.nowInstant(),
                r.submissionNo,
                r.sellerId,
                r.externalRef,
                r.revision,
                r.clientType,
                offerIds,
                Boolean.TRUE.equals(r.publishIntent),
                BizCoded.NONE));
    }

    /** 产品审核驳回（没有字段级标注时记一条 REVIEW_OTHER，定位到 Sources 章节供复核）。 */
    void markRejectedByProductReview(ListingSubmissionRow r) {
        List<Issue> all = new ArrayList<>(store.issues(r));
        all.add(new Issue(
                IssueCode.REVIEW_OTHER.name(),
                IssueSeverity.ERROR,
                new com.yuanyuan.product.api.ListingProtocolApi.IssueLocation(
                        com.yuanyuan.product.api.ListingProtocolApi.LocationKind.SECTION, null, "Sources", null),
                "The product submission was rejected in catalog review.",
                null,
                IssueCode.REVIEW_OTHER.suggestion()));
        int errors = (int)
                all.stream().filter(i -> i.severity() == IssueSeverity.ERROR).count();
        LocalDateTime now = store.now();
        store.transition(
                r,
                SubmissionStatus.IN_REVIEW,
                SubmissionStatus.REJECTED,
                u -> u.set("issues", store.issuesJson(all))
                        .set("error_count", errors)
                        .set("warning_count", all.size() - errors)
                        .set("reviewed_at", now));
        events.publishEvent(new ListingSubmissionRejected(
                DomainEvent.newEventId(),
                r.submissionNo,
                store.nowInstant(),
                r.submissionNo,
                r.sellerId,
                r.externalRef,
                r.revision,
                r.clientType,
                1,
                BizCoded.NONE));
    }
}
