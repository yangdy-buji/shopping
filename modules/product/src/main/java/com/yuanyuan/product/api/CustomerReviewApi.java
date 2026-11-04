package com.yuanyuan.product.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 买家评价（设计“评价（一期迭代 1）”BuyerReviewApi；迭代 5 切片 5B，变更 iteration-5 #30–#59）。调用方：web-buyer。
 * 为区别于商品审核（product:review），类型名用 CustomerReview 前缀（#31）。
 * <ul>
 *   <li>资格：已完成子单的实物 GOODS 行（OrderCompleted，赠品与服务行不生成），可评价期 90 天；同一买家同一款只保留一条主评，
 *       再次购买同款时提交视为更新原评价（旧内容记入 review_revision，更新后重新审核）；主评之外可追评一次；</li>
 *   <li>incentivized 由系统判定（买家不能填写）；自动审核规则不读星级（审核标准与星级无关）；</li>
 *   <li>id 一律 long，web 层转字符串。</li>
 * </ul>
 */
public interface CustomerReviewApi {

    /** 待评价的订单行（未过期；已评价的行可用来更新同款主评，列在 updatable 中）。 */
    List<EligibleItemView> pendingToReview(long userId);

    /** 提交主评（同款已有主评时视为更新）。幂等：同一内容重复提交只更新一次（版本与内容相同即返回原结果）。 */
    SubmitResult submit(SubmitReviewCommand command);

    /** 追评（每条主评一次，主评之后、可评价期内）。 */
    SubmitResult followUp(FollowUpCommand command);

    /** 买家删除自己的评价（主评连同追评）。 */
    void delete(long userId, long reviewId);

    /** “有帮助”：每人每条一次，不能给自己投。 */
    void markHelpful(long userId, long reviewId);

    /** 举报：每人每条一次，进入人工队列（不自动隐藏）。 */
    void report(long userId, long reviewId, ReportReason reason);

    /** 款级评价列表（只含已发布主评，带追评、商家回复与已审核图片）；不按星级降权，星级只用于买家自选筛选。 */
    PageResult<ReviewView> listByFamily(ReviewListQuery query, PageQuery page);

    /** 款级评分汇总（无评价时 average 为空、count 为 0）。 */
    RatingSummary summary(long familyId);

    /** 款级评分汇总（批量，搜索建索引用；没有评价的款不在结果中）。 */
    Map<Long, RatingSummary> summaries(java.util.Collection<Long> familyIds);

    /** 款下全部产品 id（搜索在 ReviewPublished / ReviewRemoved 后按款重建评分）。 */
    List<Long> productIdsOfFamily(long familyId);

    /** 我的评价（含待审核与未通过，带未通过原因）。 */
    PageResult<MyReviewView> myReviews(long userId, PageQuery page);

    /** 评价图片预签名上传（私有前缀，审核通过后才转存公开）。 */
    MediaUpload createMediaUpload(long userId, String contentType, long contentLength);

    /**
     * 邀评邮件“不再邀请评价”链接的令牌对应的买家（签名校验，免登录）；令牌无效返回空。
     * 退出状态本身已并入通知模块的统一偏好（REVIEW_INVITATION_EMAIL，变更 iteration-5 #157），由 web-buyer 写入。
     */
    Optional<Long> invitationOptOutUser(String token);

    /** 隐私导出：本人的全部评价（含已删除以外的状态）。 */
    List<MyReviewView> exportForPrivacy(long userId);

    // ---------------------------------------------------------------- 类型

    enum ReviewStatus {
        PENDING,
        PUBLISHED,
        REJECTED,
        DELETED
    }

    enum ReviewSort {
        NEWEST,
        MOST_HELPFUL
    }

    /** 作者身份：员工与关联方的评价须标明（FTC 16 CFR 465）。 */
    enum AuthorRelation {
        BUYER,
        EMPLOYEE,
        AFFILIATE
    }

    enum ReportReason {
        SPAM,
        OFFENSIVE,
        PERSONAL_INFO,
        NOT_ABOUT_PRODUCT,
        FAKE,
        OTHER
    }

    /**
     * @param authorName 展示用昵称（调用方取自账号资料，评价模块脱敏后存快照；为空显示 Customer）
     * @param mediaKeys createMediaUpload 签发给本人的 key（≤ 6），更新时为完整列表（未列出的旧图删除）
     */
    record SubmitReviewCommand(
            long userId, long itemId, int rating, String content, List<String> mediaKeys, String authorName) {}

    record FollowUpCommand(long userId, long itemId, String content, List<String> mediaKeys) {}

    record SubmitResult(long reviewId, ReviewStatus status, boolean updated) {}

    /**
     * @param reviewedReviewId 同款已有本人主评时为该评价 id（提交即更新原评价）
     * @param canFollowUp 已有主评、尚未追评且未过期
     */
    record EligibleItemView(
            long itemId,
            String orderNo,
            long productId,
            long familyId,
            String title,
            String variantText,
            String image,
            Instant expiresAt,
            Long reviewedReviewId,
            boolean canFollowUp) {}

    record ReviewListQuery(long familyId, Long onlyProductId, Integer star, boolean withMediaOnly, ReviewSort sort) {}

    record ReviewView(
            long reviewId,
            long productId,
            String maskedNickname,
            boolean verifiedPurchase,
            boolean incentivized,
            AuthorRelation authorRelation,
            Integer rating,
            String content,
            List<String> mediaUrls,
            String variantText,
            ReviewView followUp,
            SellerReplyView sellerReply,
            int helpfulCount,
            boolean edited,
            Instant publishedAt) {}

    record SellerReplyView(String content, Instant repliedAt) {}

    /** average 保留一位小数（HALF_UP）；starCounts 键 1–5 齐全。 */
    record RatingSummary(
            long familyId, BigDecimal average, int count, Map<Integer, Integer> starCounts, int mediaCount) {}

    record MyReviewView(
            long reviewId,
            int seq,
            long itemId,
            long productId,
            long familyId,
            String title,
            String variantText,
            Integer rating,
            String content,
            ReviewStatus status,
            String rejectReason,
            List<MyMediaView> media,
            boolean incentivized,
            Instant createdAt,
            Instant publishedAt) {}

    /** 本人图片：已通过为公开地址，待审核为 10 分钟签名地址（不落库、不写日志）。 */
    record MyMediaView(String key, String url, String status) {}

    record MediaUpload(String key, String uploadUrl, Instant expiresAt, Map<String, String> headers) {}
}
