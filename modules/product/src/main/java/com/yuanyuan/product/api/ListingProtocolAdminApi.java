package com.yuanyuan.product.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.api.ListingProtocolApi.Issue;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionStatus;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionView;
import java.time.Instant;
import java.util.List;

/** 发品协议的运营侧接口（web-admin“发品 / 提交记录”与“产品库与审核”）。 */
public interface ListingProtocolAdminApi {

    /** 全部商家的提交（一期只有自营）；sellerId 为空不过滤；overdue 只看审核中且已过审核时限的（口径同待办 LISTING_REVIEW_OVERDUE）。 */
    PageResult<SubmissionView> list(AdminSubmissionQuery query, PageQuery page);

    /** 发品指标与规则命中（商品巡检，管理后台 #5，变更 iteration-5 #256）：近 days 天（1–366）提交，按渠道汇总。 */
    ListingMetricsView metrics(int days);

    /** @param passRate 审核通过 /（通过 + 驳回），无审核结果为空 */
    record ListingChannelMetrics(
            ClientType clientType,
            long total,
            long validationFailed,
            long inReview,
            long approved,
            long rejected,
            java.math.BigDecimal passRate,
            Long avgReviewMinutes) {}

    record ListingIssueHit(String code, String severity, long hits) {}

    record ListingMetricsView(int days, List<ListingChannelMetrics> channels, List<ListingIssueHit> topIssues) {}

    /** 详情：含 Markdown 原文，便于按问题行号高亮。 */
    SubmissionDetail get(String submissionNo);

    /** 驳回：须至少一条带位置（字段路径或章节）的 Issue；IN_REVIEW 才可驳回；已生成产品提交的同时驳回之。 */
    SubmissionView reject(String submissionNo, long reviewerId, java.util.List<Issue> issues);

    /**
     * 审核通过：仅用于全部命中产品库、没有产品提交的发品（有产品提交的由产品审核 ProductSubmissionReviewed 驱动）。
     */
    SubmissionView approve(String submissionNo, long reviewerId);

    record AdminSubmissionQuery(
            Long sellerId,
            String submissionNo,
            String externalRef,
            SubmissionStatus status,
            ClientType clientType,
            Long categoryId,
            Instant from,
            Instant to,
            boolean overdue) {

        /** 不筛超时。 */
        public AdminSubmissionQuery(
                Long sellerId,
                String submissionNo,
                String externalRef,
                SubmissionStatus status,
                ClientType clientType,
                Long categoryId,
                Instant from,
                Instant to) {
            this(sellerId, submissionNo, externalRef, status, clientType, categoryId, from, to, false);
        }
    }

    record SubmissionDetail(
            SubmissionView submission,
            long sellerId,
            String specVersion,
            String categorySpecEtag,
            String contentSha256,
            String markdown,
            String clientId,
            Long operatorId,
            Long productSubmissionId,
            Instant reviewDeadlineAt) {}
}
