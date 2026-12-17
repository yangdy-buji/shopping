package com.yuanyuan.product.application.review;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.CustomerReviewApi;
import com.yuanyuan.product.api.CustomerReviewError;
import com.yuanyuan.product.domain.review.ReviewAutoModerator;
import com.yuanyuan.product.domain.review.ReviewRules;
import com.yuanyuan.product.infrastructure.review.ReviewEligibilityStore.EligibilityRow;
import com.yuanyuan.product.infrastructure.review.ReviewInteractionStore.ReplyRow;
import com.yuanyuan.product.infrastructure.review.ReviewStore.MediaRow;
import com.yuanyuan.product.infrastructure.review.ReviewStore.ReviewRow;
import com.yuanyuan.product.infrastructure.review.ReviewStore.StatRow;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 买家评价（CustomerReviewApi；迭代 5 切片 5B）。规则：
 * <ul>
 *   <li>只能评价本人的、未过期的资格行；同一买家同一款一条主评（uk_user_family_seq），再次购买同款提交即更新原评价：
 *       旧内容写 review_revision，更新后重新自动审核（可疑进入人工队列）；内容、星级与图片都未变的重复提交按幂等返回；</li>
 *   <li>追评一次（seq = 1），须已有主评；追评没有星级；</li>
 *   <li>incentivized 取资格行的激励来源（系统判定），作者身份默认 BUYER；</li>
 *   <li>自动审核通过即发布；图片总是先待审核，人工通过后才公开；</li>
 *   <li>状态变化后同一事务按款重算 review_stat 并发事件。</li>
 * </ul>
 */
@Service
class CustomerReviewService implements CustomerReviewApi {

    private final ReviewCore core;
    private final ReviewInvitationTokens tokens;

    CustomerReviewService(ReviewCore core, ReviewInvitationTokens tokens) {
        this.core = core;
        this.tokens = tokens;
    }

    // ---------------------------------------------------------------- 待评价

    @Override
    @Transactional(readOnly = true)
    public List<EligibleItemView> pendingToReview(long userId) {
        LocalDateTime now = core.now();
        List<EligibleItemView> out = new ArrayList<>();
        Map<Long, Optional<ReviewRow>> mains = new LinkedHashMap<>();
        for (EligibilityRow e : core.eligibilities.eligibilitiesOf(userId, now)) {
            Optional<ReviewRow> main = mains.computeIfAbsent(
                    e.familyId(), f -> core.store.reviewOf(userId, f, 0, false).filter(r -> !deleted(r)));
            boolean followedUp = main.isPresent()
                    && core.store
                            .reviewOf(userId, e.familyId(), 1, false)
                            .filter(r -> !deleted(r))
                            .isPresent();
            boolean reviewedHere = main.isPresent() && main.get().itemId() == e.itemId();
            // 已评价且已追评的行不再列出；本行就是主评依据且已追评的也不列
            if (reviewedHere && followedUp) {
                continue;
            }
            ReviewCore.Snapshot snap = core.snapshot(e.offerSnapshot());
            out.add(new EligibleItemView(
                    e.itemId(),
                    e.orderNo(),
                    e.productId(),
                    e.familyId(),
                    snap.title(),
                    snap.variantText(),
                    snap.image(),
                    instant(e.expiresAt()),
                    main.map(ReviewRow::id).orElse(null),
                    main.isPresent() && !followedUp));
        }
        return out;
    }

    // ---------------------------------------------------------------- 提交 / 更新

    /**
     * 买家提交或修改主评价（同一买家同一款式只有一条，按资格行校验可评）：星级与正文校验，昵称打码。没有就新建；已有且内容、星级、图片都没变的
     * 直接返回原状态；否则把旧内容记入修订历史并整条改回待审（按 version 条件更新）。同步图片后走自动审核与发布，资格记为已评，
     * 按发布状态变化通知汇总与搜索（已发布的改后仍发布也会通知）。
     */
    @Override
    @Transactional
    public SubmitResult submit(SubmitReviewCommand cmd) {
        if (!ReviewRules.validRating(cmd.rating())) {
            throw invalid("rating");
        }
        String content = ReviewRules.normalizeContent(cmd.content(), ReviewRules.MAX_CONTENT);
        if (content == null) {
            throw invalid("content");
        }
        List<String> keys = mediaKeys(cmd.userId(), cmd.mediaKeys());
        EligibilityRow e = eligible(cmd.userId(), cmd.itemId());
        String name = ReviewRules.maskNickname(cmd.authorName());
        LocalDateTime now = core.now();
        Optional<ReviewRow> existing = core.store.reviewOf(cmd.userId(), e.familyId(), 0, true);
        ReviewRow saved;
        boolean updated;
        boolean wasPublished;
        if (existing.isEmpty()) {
            saved = newReview(cmd, e, content, keys, name, now);
            core.store.insertReview(saved);
            updated = false;
            wasPublished = false;
        } else {
            ReviewRow old = existing.get();
            if (!deleted(old) && sameContent(old, e, cmd.rating(), content, keys)) {
                return new SubmitResult(old.id(), ReviewStatus.valueOf(old.status()), true);
            }
            if (!deleted(old) && !old.content().isEmpty()) {
                core.interactions.insertRevision(
                        core.s.nextId(), old.id(), old.rating(), old.content(), old.itemId(), now);
            }
            wasPublished = ReviewCore.PUBLISHED.equals(old.status());
            saved = revisedReview(old, e, cmd, content, keys, name, now);
            if (core.store.updateContent(saved, old.version()) == 0) {
                throw new BizException(CustomerReviewError.REVIEW_STATE_CONFLICT);
            }
            updated = true;
        }
        syncMedia(saved.id(), keys);
        ReviewRow done = moderateAndPublish(saved);
        core.eligibilities.setEligibilityStatus(e.itemId(), "REVIEWED", now);
        boolean nowPublished = ReviewCore.PUBLISHED.equals(done.status());
        // 已发布 → 已发布（更新了星级或内容）也发 ReviewPublished：汇总已变，搜索按款重建评分
        core.afterChange(done, wasPublished && !nowPublished, nowPublished, "EDIT_PENDING");
        return new SubmitResult(done.id(), ReviewStatus.valueOf(done.status()), updated);
    }

    /** 新建主评价行（待审核，取新 id）。 */
    private ReviewRow newReview(
            SubmitReviewCommand cmd,
            EligibilityRow e,
            String content,
            List<String> keys,
            String name,
            LocalDateTime now) {
        long id = core.s.nextId();
        return new ReviewRow(
                id,
                null,
                0,
                e.itemId(),
                e.userId(),
                e.sellerId(),
                e.productId(),
                e.offerId(),
                e.offerSnapshot(),
                cmd.rating(),
                content,
                keys.isEmpty() ? 0 : 1,
                e.familyId(),
                e.incentiveSource() == null ? 0 : 1,
                AuthorRelation.BUYER.name(),
                name,
                ReviewCore.PENDING,
                null,
                0,
                0,
                now,
                null,
                now);
    }

    /** 用新内容改写已有主评价行（整条改回待审核，保留 id、作者关系、有用数、version 与创建时间）。 */
    private static ReviewRow revisedReview(
            ReviewRow old,
            EligibilityRow e,
            SubmitReviewCommand cmd,
            String content,
            List<String> keys,
            String name,
            LocalDateTime now) {
        return new ReviewRow(
                old.id(),
                null,
                0,
                e.itemId(),
                old.userId(),
                old.sellerId(),
                e.productId(),
                e.offerId(),
                e.offerSnapshot(),
                cmd.rating(),
                content,
                keys.isEmpty() ? 0 : 1,
                old.familyId(),
                e.incentiveSource() == null ? 0 : 1,
                old.authorRelation(),
                name,
                ReviewCore.PENDING,
                null,
                old.helpfulCount(),
                old.version(),
                old.createdAt(),
                null,
                now);
    }

    /**
     * 买家追评（每条主评价一次；主评价须存在且未删除、未被拒）：已有未删除的追评时拒绝，删过的追评覆盖重写。追评没有星级，沿用主评价的
     * 作者与激励标记，进待审后走自动审核与发布；本行与主评价的订单行资格都记为已追评。
     */
    @Override
    @Transactional
    public SubmitResult followUp(FollowUpCommand cmd) {
        String content = ReviewRules.normalizeContent(cmd.content(), ReviewRules.MAX_CONTENT);
        if (content == null) {
            throw invalid("content");
        }
        List<String> keys = mediaKeys(cmd.userId(), cmd.mediaKeys());
        EligibilityRow e = eligible(cmd.userId(), cmd.itemId());
        ReviewRow main = core.store
                .reviewOf(cmd.userId(), e.familyId(), 0, true)
                .filter(r -> !deleted(r) && !ReviewCore.REJECTED.equals(r.status()))
                .orElseThrow(() -> new BizException(CustomerReviewError.REVIEW_FOLLOW_UP_NOT_ALLOWED));
        Optional<ReviewRow> existing = core.store.reviewOf(cmd.userId(), e.familyId(), 1, true);
        if (existing.isPresent() && !deleted(existing.get())) {
            throw new BizException(CustomerReviewError.REVIEW_FOLLOW_UP_NOT_ALLOWED);
        }
        LocalDateTime now = core.now();
        ReviewRow saved;
        if (existing.isEmpty()) {
            saved = newFollowUp(main, e, content, keys, now);
            core.store.insertReview(saved);
        } else {
            ReviewRow old = existing.get();
            saved = rewrittenFollowUp(old, main, e, content, keys, now);
            if (core.store.updateContent(saved, old.version()) == 0) {
                throw new BizException(CustomerReviewError.REVIEW_STATE_CONFLICT);
            }
        }
        syncMedia(saved.id(), keys);
        ReviewRow done = moderateAndPublish(saved);
        core.eligibilities.setEligibilityStatus(e.itemId(), "FOLLOWED_UP", now);
        if (main.itemId() != e.itemId()) {
            core.eligibilities.setEligibilityStatus(main.itemId(), "FOLLOWED_UP", now);
        }
        core.afterChange(done, false, ReviewCore.PUBLISHED.equals(done.status()), null);
        return new SubmitResult(done.id(), ReviewStatus.valueOf(done.status()), false);
    }

    /** 新建追评行（seq = 1，没有星级，沿用主评价的作者与激励标记，待审核，取新 id）。 */
    private ReviewRow newFollowUp(
            ReviewRow main, EligibilityRow e, String content, List<String> keys, LocalDateTime now) {
        return new ReviewRow(
                core.s.nextId(),
                main.id(),
                1,
                e.itemId(),
                main.userId(),
                main.sellerId(),
                e.productId(),
                e.offerId(),
                e.offerSnapshot(),
                null,
                content,
                keys.isEmpty() ? 0 : 1,
                main.familyId(),
                main.incentivized(),
                main.authorRelation(),
                main.authorName(),
                ReviewCore.PENDING,
                null,
                0,
                0,
                now,
                null,
                now);
    }

    /** 覆盖重写删过的追评行（保留 id、version 与创建时间，待审核）。 */
    private static ReviewRow rewrittenFollowUp(
            ReviewRow old, ReviewRow main, EligibilityRow e, String content, List<String> keys, LocalDateTime now) {
        return new ReviewRow(
                old.id(),
                main.id(),
                1,
                e.itemId(),
                old.userId(),
                old.sellerId(),
                e.productId(),
                e.offerId(),
                e.offerSnapshot(),
                null,
                content,
                keys.isEmpty() ? 0 : 1,
                old.familyId(),
                main.incentivized(),
                main.authorRelation(),
                main.authorName(),
                ReviewCore.PENDING,
                null,
                0,
                old.version(),
                old.createdAt(),
                null,
                now);
    }

    /** 自动审核：通过即发布，可疑留在 PENDING 进人工队列。 */
    private ReviewRow moderateAndPublish(ReviewRow r) {
        ReviewAutoModerator.Outcome o = core.autoModerate(r.id(), r.content());
        if (o.result() != ReviewAutoModerator.Result.PASS) {
            return r;
        }
        LocalDateTime now = core.now();
        core.store.transition(r.id(), ReviewCore.PENDING, ReviewCore.PUBLISHED, null, now, now);
        return core.store.review(r.id(), false).orElse(r);
    }

    /** 以本次提交的 key 列表为准：保留已有的、删除未列出的、新增的进入待审核。 */
    private void syncMedia(long reviewId, List<String> keys) {
        List<MediaRow> current = core.store.media(reviewId);
        Set<String> wanted = new LinkedHashSet<>(keys);
        for (MediaRow m : current) {
            if (!wanted.remove(m.objectKey())) {
                core.dropOne(m);
            }
        }
        int sort = current.size();
        for (String k : wanted) {
            core.store.insertMedia(core.s.nextId(), reviewId, k, sort++, core.now());
        }
    }

    private boolean sameContent(ReviewRow old, EligibilityRow e, int rating, String content, List<String> keys) {
        if (old.itemId() != e.itemId()
                || !Objects.equals(old.rating(), rating)
                || !old.content().equals(content)) {
            return false;
        }
        List<String> current =
                core.store.media(old.id()).stream().map(MediaRow::objectKey).toList();
        return current.equals(keys);
    }

    private EligibilityRow eligible(long userId, long itemId) {
        EligibilityRow e = core.eligibilities
                .eligibility(itemId, true)
                .filter(x -> x.userId() == userId)
                .orElseThrow(() -> new BizException(CustomerReviewError.REVIEW_NOT_ELIGIBLE));
        if (!ReviewRules.open(e.status(), instant(e.expiresAt()), core.instant())) {
            throw new BizException(CustomerReviewError.REVIEW_ELIGIBILITY_EXPIRED);
        }
        return e;
    }

    private static List<String> mediaKeys(long userId, List<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }
        List<String> distinct = keys.stream().distinct().toList();
        if (distinct.size() > ReviewRules.MAX_MEDIA) {
            throw invalid("tooManyImages");
        }
        for (String k : distinct) {
            if (!ReviewRules.ownsUploadKey(userId, k)) {
                throw invalid("invalidImage");
            }
        }
        return distinct;
    }

    // ---------------------------------------------------------------- 删除、投票、举报

    @Override
    @Transactional
    public void delete(long userId, long reviewId) {
        ReviewRow r = core.store
                .review(reviewId, true)
                .filter(x -> x.userId() == userId && !deleted(x))
                .orElseThrow(() -> new BizException(CustomerReviewError.REVIEW_NOT_FOUND));
        List<ReviewRow> targets = new ArrayList<>();
        targets.add(r);
        if (r.seq() == 0) {
            core.store.followUpOf(r.id()).filter(f -> !deleted(f)).ifPresent(targets::add);
        }
        LocalDateTime now = core.now();
        for (ReviewRow t : targets) {
            core.store.transition(t.id(), t.status(), ReviewCore.DELETED, null, null, now);
            core.dropMedia(t.id());
            core.afterChange(t, ReviewCore.PUBLISHED.equals(t.status()), false, "BUYER_DELETED");
        }
    }

    @Override
    @Transactional
    public void markHelpful(long userId, long reviewId) {
        ReviewRow r = published(reviewId);
        if (r.userId() == userId) {
            throw new BizException(CustomerReviewError.REVIEW_OWN_REVIEW);
        }
        core.interactions.vote(reviewId, userId, core.now());
    }

    @Override
    @Transactional
    public void report(long userId, long reviewId, ReportReason reason) {
        if (reason == null) {
            throw invalid("reportReason");
        }
        ReviewRow r = published(reviewId);
        if (r.userId() == userId) {
            throw new BizException(CustomerReviewError.REVIEW_OWN_REVIEW);
        }
        core.interactions.insertReport(core.s.nextId(), reviewId, userId, reason.name(), core.now());
    }

    private ReviewRow published(long reviewId) {
        return core.store
                .review(reviewId, false)
                .filter(x -> ReviewCore.PUBLISHED.equals(x.status()))
                .orElseThrow(() -> new BizException(CustomerReviewError.REVIEW_NOT_FOUND));
    }

    // ---------------------------------------------------------------- 展示

    @Override
    @Transactional(readOnly = true)
    public PageResult<ReviewView> listByFamily(ReviewListQuery q, PageQuery page) {
        Integer star = q.star();
        if (star != null && !ReviewRules.validRating(star)) {
            throw invalid("rating");
        }
        long total = core.store.countPublished(q.familyId(), q.onlyProductId(), star, q.withMediaOnly());
        List<ReviewRow> rows = total == 0
                ? List.of()
                : core.store.pagePublished(
                        q.familyId(),
                        q.onlyProductId(),
                        star,
                        q.withMediaOnly(),
                        q.sort() == ReviewSort.MOST_HELPFUL,
                        page.offset(),
                        page.size());
        return PageResult.of(views(rows), total, page);
    }

    List<ReviewView> views(List<ReviewRow> mains) {
        if (mains.isEmpty()) {
            return List.of();
        }
        List<Long> ids = mains.stream().map(ReviewRow::id).toList();
        Map<Long, ReviewRow> followUps = core.store.publishedFollowUps(ids).stream()
                .collect(Collectors.toMap(ReviewRow::parentId, Function.identity(), (a, b) -> a));
        List<Long> all = new ArrayList<>(ids);
        followUps.values().forEach(f -> all.add(f.id()));
        Map<Long, List<String>> media = core.store.mediaOf(all).stream()
                .filter(m -> "APPROVED".equals(m.status()) && m.url() != null)
                .collect(Collectors.groupingBy(
                        MediaRow::reviewId,
                        LinkedHashMap::new,
                        Collectors.mapping(MediaRow::url, Collectors.toList())));
        Map<Long, ReplyRow> replies = core.interactions.replies(ids).stream()
                .collect(Collectors.toMap(ReplyRow::reviewId, Function.identity(), (a, b) -> a));
        Set<Long> edited = core.interactions.revisedIds(ids);
        List<ReviewView> out = new ArrayList<>();
        for (ReviewRow r : mains) {
            ReviewRow f = followUps.get(r.id());
            ReplyRow reply = replies.get(r.id());
            out.add(view(
                    r,
                    media.getOrDefault(r.id(), List.of()),
                    f == null ? null : view(f, media.getOrDefault(f.id(), List.of()), null, null, false),
                    reply == null ? null : new SellerReplyView(reply.content(), instant(reply.updatedAt())),
                    edited.contains(r.id())));
        }
        return out;
    }

    private ReviewView view(
            ReviewRow r, List<String> mediaUrls, ReviewView followUp, SellerReplyView reply, boolean edited) {
        return new ReviewView(
                r.id(),
                r.productId(),
                ReviewRules.displayName(r.authorName(), SiteContext.chinaSite()),
                true,
                r.incentivized() == 1,
                AuthorRelation.valueOf(r.authorRelation()),
                r.rating(),
                r.content(),
                mediaUrls,
                core.snapshot(r.offerSnapshot()).variantText(),
                followUp,
                reply,
                r.helpfulCount(),
                edited,
                instant(r.publishedAt()));
    }

    @Override
    @Transactional(readOnly = true)
    public RatingSummary summary(long familyId) {
        return summaryOf(familyId, core.store.stat(familyId).orElse(null));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<Long, RatingSummary> summaries(java.util.Collection<Long> familyIds) {
        if (familyIds == null || familyIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, RatingSummary> out = new LinkedHashMap<>();
        for (StatRow s :
                core.store.stats(familyIds.stream().distinct().limit(500).toList())) {
            if (s.reviewCount() > 0) {
                out.put(s.familyId(), summaryOf(s.familyId(), s));
            }
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<Long> productIdsOfFamily(long familyId) {
        return core.store.productIdsOfFamily(familyId);
    }

    static RatingSummary summaryOf(long familyId, StatRow s) {
        Map<Integer, Integer> stars = new LinkedHashMap<>();
        stars.put(5, s == null ? 0 : s.star5());
        stars.put(4, s == null ? 0 : s.star4());
        stars.put(3, s == null ? 0 : s.star3());
        stars.put(2, s == null ? 0 : s.star2());
        stars.put(1, s == null ? 0 : s.star1());
        int count = s == null ? 0 : s.reviewCount();
        return new RatingSummary(
                familyId,
                s == null ? null : ReviewRules.average(s.ratingSum(), count),
                count,
                stars,
                s == null ? 0 : s.mediaCount());
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<MyReviewView> myReviews(long userId, PageQuery page) {
        long total = core.store.countReviewsOfUser(userId);
        List<ReviewRow> rows =
                total == 0 ? List.of() : core.store.pageReviewsOfUser(userId, page.offset(), page.size());
        return PageResult.of(myViews(rows), total, page);
    }

    @Override
    @Transactional(readOnly = true)
    public List<MyReviewView> exportForPrivacy(long userId) {
        return myViews(core.store.reviewsOfUser(userId).stream()
                .filter(r -> !deleted(r))
                .toList());
    }

    private List<MyReviewView> myViews(List<ReviewRow> rows) {
        Map<Long, List<MediaRow>> media = core
                .store
                .mediaOf(rows.stream().map(ReviewRow::id).toList())
                .stream()
                .collect(Collectors.groupingBy(MediaRow::reviewId));
        return rows.stream()
                .map(r -> {
                    ReviewCore.Snapshot snap = core.snapshot(r.offerSnapshot());
                    List<MyMediaView> mv = media.getOrDefault(r.id(), List.of()).stream()
                            .map(m -> new MyMediaView(
                                    m.objectKey(),
                                    "APPROVED".equals(m.status()) ? m.url() : core.media.viewUrl(m.objectKey()),
                                    m.status()))
                            .toList();
                    return new MyReviewView(
                            r.id(),
                            r.seq(),
                            r.itemId(),
                            r.productId(),
                            r.familyId(),
                            snap.title(),
                            snap.variantText(),
                            r.rating(),
                            r.content(),
                            ReviewStatus.valueOf(r.status()),
                            r.rejectReason(),
                            mv,
                            r.incentivized() == 1,
                            instant(r.createdAt()),
                            instant(r.publishedAt()));
                })
                .toList();
    }

    // ---------------------------------------------------------------- 图片与邀评退出

    @Override
    public MediaUpload createMediaUpload(long userId, String contentType, long contentLength) {
        return core.media.createUpload(userId, contentType, contentLength);
    }

    @Override
    public Optional<Long> invitationOptOutUser(String token) {
        return tokens.verify(token);
    }

    // ---------------------------------------------------------------- 工具

    static boolean deleted(ReviewRow r) {
        return ReviewCore.DELETED.equals(r.status());
    }

    static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(java.time.ZoneOffset.UTC);
    }

    static BizException invalid(String variant) {
        return new BizException(
                CustomerReviewError.REVIEW_INPUT_INVALID,
                MessageText.variant(CustomerReviewError.REVIEW_INPUT_INVALID, variant));
    }
}
