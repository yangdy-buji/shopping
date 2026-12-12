package com.yuanyuan.product.application.review;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.product.api.CustomerReviewApi.AuthorRelation;
import com.yuanyuan.product.api.CustomerReviewApi.ReviewStatus;
import com.yuanyuan.product.api.CustomerReviewError;
import com.yuanyuan.product.api.CustomerReviewModerationApi;
import com.yuanyuan.product.domain.review.ReviewRules;
import com.yuanyuan.product.infrastructure.review.ReviewEligibilityStore.EligibilityRow;
import com.yuanyuan.product.infrastructure.review.ReviewInteractionStore.ReplyRow;
import com.yuanyuan.product.infrastructure.review.ReviewStore.MediaRow;
import com.yuanyuan.product.infrastructure.review.ReviewStore.ReviewRow;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 评价运营（CustomerReviewModerationApi；迭代 5 切片 5B）。人工审核只按公开的不通过原因（reasonCode），不读星级；
 * 每次决定写 review_moderation（MANUAL）留痕。商家只能回复，接口上没有隐藏或删除评价的能力。
 */
@Service
class ReviewModerationService implements CustomerReviewModerationApi {

    private final ReviewCore core;

    ReviewModerationService(ReviewCore core) {
        this.core = core;
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<ModerationTaskView> queue(PageQuery page) {
        long total = core.store.countQueue(null);
        List<ReviewRow> rows = total == 0 ? List.of() : core.store.pageQueue(page.offset(), page.size());
        return PageResult.of(
                rows.stream()
                        .map(r -> new ModerationTaskView(
                                r.id(),
                                r.seq(),
                                r.productId(),
                                r.familyId(),
                                core.snapshot(r.offerSnapshot()).title(),
                                r.rating(),
                                r.content(),
                                ReviewStatus.valueOf(r.status()),
                                core.codes(core.interactions
                                        .latestAutoRuleCodes(r.id())
                                        .orElse(null)),
                                core.interactions.countOpenReports(r.id()),
                                (int) core.store.media(r.id()).stream()
                                        .filter(m -> ReviewCore.PENDING.equals(m.status()))
                                        .count(),
                                CustomerReviewService.instant(r.createdAt())))
                        .toList(),
                total,
                page);
    }

    @Override
    @Transactional(readOnly = true)
    public long queueSize() {
        return core.store.countQueue(null);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<AdminReviewView> list(AdminReviewQuery q, PageQuery page) {
        String status = q.status() == null ? null : q.status().name();
        long total = core.store.countAdmin(q.sellerId(), status, q.star(), q.replied(), q.familyId(), q.productId());
        List<ReviewRow> rows = total == 0
                ? List.of()
                : core.store.pageAdmin(
                        q.sellerId(),
                        status,
                        q.star(),
                        q.replied(),
                        q.familyId(),
                        q.productId(),
                        page.offset(),
                        page.size());
        Map<Long, ReplyRow> replies = core
                .interactions
                .replies(rows.stream().map(ReviewRow::id).toList())
                .stream()
                .collect(Collectors.toMap(ReplyRow::reviewId, Function.identity(), (a, b) -> a));
        return PageResult.of(
                rows.stream().map(r -> admin(r, replies.get(r.id()))).toList(), total, page);
    }

    private AdminReviewView admin(ReviewRow r, ReplyRow reply) {
        ReviewCore.Snapshot snap = core.snapshot(r.offerSnapshot());
        return new AdminReviewView(
                r.id(),
                r.seq(),
                r.userId(),
                r.productId(),
                r.familyId(),
                snap.title(),
                snap.variantText(),
                r.authorName(),
                r.rating(),
                r.content(),
                ReviewStatus.valueOf(r.status()),
                r.rejectReason(),
                r.incentivized() == 1,
                AuthorRelation.valueOf(r.authorRelation()),
                r.helpfulCount(),
                r.hasMedia() == 1,
                reply == null ? null : reply.content(),
                CustomerReviewService.instant(r.createdAt()),
                CustomerReviewService.instant(r.publishedAt()));
    }

    @Override
    @Transactional(readOnly = true)
    public AdminReviewDetail detail(long reviewId) {
        ReviewRow r = found(reviewId, false);
        ReplyRow reply =
                core.interactions.replies(List.of(r.id())).stream().findFirst().orElse(null);
        Optional<EligibilityRow> e = core.eligibilities.eligibility(r.itemId(), false);
        AdminReviewView followUp = r.seq() == 0
                ? core.store.followUpOf(r.id()).map(f -> admin(f, null)).orElse(null)
                : null;
        return new AdminReviewDetail(
                admin(r, reply),
                e.map(EligibilityRow::orderNo).orElse(null),
                e.map(EligibilityRow::incentiveSource).orElse(null),
                followUp,
                core.store.media(r.id()).stream()
                        .map(m -> new MediaItem(
                                m.id(),
                                m.status(),
                                "APPROVED".equals(m.status()) ? m.url() : core.media.viewUrl(m.objectKey())))
                        .toList(),
                core.interactions.revisions(r.id()).stream()
                        .map(v -> new RevisionItem(
                                v.rating(), v.content(), v.itemId(), CustomerReviewService.instant(v.createdAt())))
                        .toList(),
                core.interactions.moderations(r.id()).stream()
                        .map(m -> new ModerationItem(
                                m.stage(),
                                m.result(),
                                core.codes(m.ruleCodes()),
                                m.reasonCode(),
                                m.operatorId(),
                                CustomerReviewService.instant(m.createdAt())))
                        .toList(),
                core.interactions.reports(r.id()).stream()
                        .map(x -> new ReportItem(x.reason(), x.status(), CustomerReviewService.instant(x.createdAt())))
                        .toList());
    }

    /**
     * 人工审核评价（已删除的不能审）：通过时待审或已拒的改为发布，待审图片逐张发布（列入拒绝的或发布失败的删除），记是否有图并驳回举报；
     * 拒绝须给出允许的原因码，评价记为已拒、待审图片删除并认定举报成立。记审核记录，按发布状态变化通知汇总与搜索。
     */
    @Override
    @Transactional
    public void decide(DecideCommand cmd) {
        ReviewRow r = found(cmd.reviewId(), true);
        if (ReviewCore.DELETED.equals(r.status())) {
            throw new BizException(CustomerReviewError.REVIEW_STATE_CONFLICT);
        }
        LocalDateTime now = core.now();
        boolean wasPublished = ReviewCore.PUBLISHED.equals(r.status());
        if (cmd.pass()) {
            if (ReviewCore.PENDING.equals(r.status()) || ReviewCore.REJECTED.equals(r.status())) {
                core.store.transition(r.id(), r.status(), ReviewCore.PUBLISHED, null, now, now);
            }
            Set<Long> rejected = cmd.rejectedMediaIds() == null ? Set.of() : new HashSet<>(cmd.rejectedMediaIds());
            boolean anyApproved = false;
            for (MediaRow m : core.store.media(r.id())) {
                if ("APPROVED".equals(m.status())) {
                    anyApproved = true;
                    continue;
                }
                if (!ReviewCore.PENDING.equals(m.status())) {
                    continue;
                }
                Optional<String> url = rejected.contains(m.id())
                        ? Optional.empty()
                        : core.media.publish(m.id(), m.objectKey(), core.instant());
                if (url.isPresent()) {
                    core.store.setMedia(m.id(), "APPROVED", url.get(), now);
                    anyApproved = true;
                } else {
                    core.media.delete(m.objectKey());
                    core.store.setMedia(m.id(), ReviewCore.REJECTED, null, now);
                }
            }
            core.store.setHasMedia(r.id(), anyApproved, now);
            core.interactions.closeReports(r.id(), "DISMISSED", now);
        } else {
            String reason = cmd.reasonCode();
            if (reason == null || !REJECT_REASONS.contains(reason)) {
                throw CustomerReviewService.invalid("rejectReason");
            }
            core.store.transition(r.id(), r.status(), ReviewCore.REJECTED, reason, null, now);
            for (MediaRow m : core.store.media(r.id())) {
                if (ReviewCore.PENDING.equals(m.status())) {
                    core.media.delete(m.objectKey());
                    core.store.setMedia(m.id(), ReviewCore.REJECTED, null, now);
                }
            }
            core.interactions.closeReports(r.id(), "UPHELD", now);
        }
        core.interactions.insertModeration(
                core.s.nextId(),
                r.id(),
                "MANUAL",
                cmd.pass() ? "PASS" : "REJECT",
                core.s.write(List.of()),
                "MANUAL",
                cmd.pass() ? null : cmd.reasonCode(),
                cmd.operatorId(),
                now);
        ReviewRow after = core.store.review(r.id(), false).orElse(r);
        boolean isPublished = ReviewCore.PUBLISHED.equals(after.status());
        core.afterChange(after, wasPublished, isPublished, "REJECTED");
    }

    @Override
    @Transactional
    public void setAuthorRelation(long reviewId, AuthorRelation relation, long operatorId) {
        if (relation == null) {
            throw CustomerReviewService.invalid("authorRelation");
        }
        ReviewRow r = found(reviewId, true);
        core.store.setAuthorRelation(r.id(), relation.name(), core.now());
        core.store.followUpOf(r.id()).ifPresent(f -> core.store.setAuthorRelation(f.id(), relation.name(), core.now()));
    }

    @Override
    @Transactional
    public void reply(long sellerId, long reviewId, String content, long operatorId) {
        String text = ReviewRules.normalizeContent(content, ReviewRules.MAX_REPLY);
        if (text == null) {
            throw CustomerReviewService.invalid("reply");
        }
        ReviewRow r = found(reviewId, false);
        if (r.sellerId() != sellerId) {
            throw new BizException(CustomerReviewError.REVIEW_NOT_FOUND);
        }
        if (r.seq() != 0 || !ReviewCore.PUBLISHED.equals(r.status())) {
            throw new BizException(CustomerReviewError.REVIEW_STATE_CONFLICT);
        }
        core.interactions.upsertReply(core.s.nextId(), r.id(), sellerId, operatorId, text, core.now());
    }

    @Override
    @Transactional
    public int deleteForPrivacy(long userId) {
        int n = 0;
        LocalDateTime now = core.now();
        for (ReviewRow r : core.store.reviewsOfUser(userId)) {
            boolean wasPublished = ReviewCore.PUBLISHED.equals(r.status());
            n += core.dropMedia(r.id());
            n += core.interactions.deleteRevisions(r.id());
            n += core.store.anonymize(r.id(), now);
            core.afterChange(r, wasPublished, false, "PRIVACY");
        }
        n += core.interactions.deleteVotesBy(userId);
        n += core.interactions.deleteReportsBy(userId);
        n += core.eligibilities.deleteEligibilities(userId);
        n += core.eligibilities.deleteOptOut(userId);
        return n;
    }

    private ReviewRow found(long reviewId, boolean forUpdate) {
        return core.store
                .review(reviewId, forUpdate)
                .orElseThrow(() -> new BizException(CustomerReviewError.REVIEW_NOT_FOUND));
    }
}
