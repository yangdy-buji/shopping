package com.yuanyuan.product.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.product.api.CustomerReviewApi.AuthorRelation;
import com.yuanyuan.product.api.CustomerReviewApi.ReviewStatus;
import java.time.Instant;
import java.util.List;

/**
 * 评价运营（设计 ReviewModerationApi + SellerReviewApi；迭代 5 切片 5B）。调用方：web-admin（写审计）。
 * 人工审核标准与星级无关：通过 / 未通过只按公开的评价规则（reasonCode），不读星级；商家只能回复，不能删除或隐藏评价。
 */
public interface CustomerReviewModerationApi {

    /** 待处理队列：待审核的评价、待审核的图片、有未处理举报的已发布评价（按提交时间先到先审）。 */
    PageResult<ModerationTaskView> queue(PageQuery page);

    /** 待处理条数（工作台待办）。 */
    long queueSize();

    /** 全部评价查询（商家视角按 sellerId；replied 为空不过滤）。 */
    PageResult<AdminReviewView> list(AdminReviewQuery query, PageQuery page);

    AdminReviewDetail detail(long reviewId);

    /**
     * 人工审核。pass：待审核 → 已发布，待审核图片除 rejectedMediaIds 外通过（转存公开前缀，去除 EXIF），未处理举报驳回；
     * 不通过：须给 reasonCode（{@link #REJECT_REASONS}），评价 → 未通过（已发布的下线并发 ReviewRemoved），图片全部不通过，举报成立。
     */
    void decide(DecideCommand command);

    /** 标注作者身份（员工 / 关联方须披露）。 */
    void setAuthorRelation(long reviewId, AuthorRelation relation, long operatorId);

    /** 商家回复（每条评价一条，可修改）；只能回复本商家的已发布主评。 */
    void reply(long sellerId, long reviewId, String content, long operatorId);

    /** 隐私删除：该买家全部评价匿名化（正文清空、DELETED）、图片删除、历史版本与投票删除。返回处理条数。 */
    int deleteForPrivacy(long userId);

    /** 不通过原因（公开的评价规则，与星级无关）。 */
    List<String> REJECT_REASONS = List.of(
            "PERSONAL_INFO",
            "PROFANITY",
            "LINK_OR_AD",
            "NOT_ABOUT_PRODUCT",
            "FAKE_OR_PAID",
            "ILLEGAL",
            "SPAM",
            "OTHER");

    record ModerationTaskView(
            long reviewId,
            int seq,
            long productId,
            long familyId,
            String title,
            Integer rating,
            String content,
            ReviewStatus status,
            List<String> ruleCodes,
            int reportCount,
            int pendingMediaCount,
            Instant createdAt) {}

    record AdminReviewQuery(
            Long sellerId, ReviewStatus status, Integer star, Boolean replied, Long familyId, Long productId) {}

    record AdminReviewView(
            long reviewId,
            int seq,
            long userId,
            long productId,
            long familyId,
            String title,
            String variantText,
            String authorName,
            Integer rating,
            String content,
            ReviewStatus status,
            String rejectReason,
            boolean incentivized,
            AuthorRelation authorRelation,
            int helpfulCount,
            boolean hasMedia,
            String reply,
            Instant createdAt,
            Instant publishedAt) {}

    /** media.url：已通过为公开地址；待审核 / 未通过为 10 分钟签名地址（只给有权限的员工）。 */
    record AdminReviewDetail(
            AdminReviewView review,
            String orderNo,
            String incentiveSource,
            AdminReviewView followUp,
            List<MediaItem> media,
            List<RevisionItem> revisions,
            List<ModerationItem> moderations,
            List<ReportItem> reports) {}

    record MediaItem(long mediaId, String status, String url) {}

    record RevisionItem(Integer rating, String content, long itemId, Instant createdAt) {}

    record ModerationItem(
            String stage,
            String result,
            List<String> ruleCodes,
            String reasonCode,
            Long operatorId,
            Instant createdAt) {}

    record ReportItem(String reason, String status, Instant createdAt) {}

    record DecideCommand(
            long reviewId, boolean pass, String reasonCode, List<Long> rejectedMediaIds, long operatorId) {}
}
