package com.yuanyuan.product.application.listing;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.product.ProductSubmissionReviewed;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionStatus;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionOfferRow;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionRow;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 审核结果回写提交状态（设计“详细设计”：ProductSubmissionReviewed 转为提交状态与 Issue 后发 ListingSubmissionApproved / Rejected；
 * OfferChanged(ON_SHELF) → PUBLISHED）。监听器按 eventId 幂等。
 */
@Component
class ListingReviewListener {

    private final ListingSubmissions store;
    private final ListingAdminService admin;
    private final ConsumedEventGuard guard;

    ListingReviewListener(ListingSubmissions store, ListingAdminService admin, ConsumedEventGuard guard) {
        this.store = store;
        this.admin = admin;
        this.guard = guard;
    }

    @ApplicationModuleListener
    void on(ProductSubmissionReviewed event) {
        if (!guard.firstTime(event.eventId(), "product.listing.submissionReviewed")) {
            return;
        }
        ListingSubmissionRow r = store.submissions.selectOne(new QueryWrapper<ListingSubmissionRow>()
                .eq("product_submission_id", event.submissionId())
                .eq("status", SubmissionStatus.IN_REVIEW.name())
                .last("LIMIT 1"));
        if (r == null) {
            return; // 非发品协议的产品提交，或提交已被撤回 / 取代
        }
        if (event.approved()) {
            admin.markApproved(r, null);
        } else {
            admin.markRejectedByProductReview(r);
        }
    }

    @ApplicationModuleListener
    void on(OfferChanged event) {
        if (event.changeType() != OfferChangeType.ON_SHELF) {
            return;
        }
        if (!guard.firstTime(event.eventId(), "product.listing.offerOnShelf")) {
            return;
        }
        for (ListingSubmissionOfferRow o : store.offers.selectList(
                new QueryWrapper<ListingSubmissionOfferRow>().eq("offer_id", event.offerId()))) {
            store.byNo(o.submissionNo)
                    .filter(r -> SubmissionStatus.APPROVED.name().equals(r.status))
                    .ifPresent(r -> store.transition(r, SubmissionStatus.APPROVED, SubmissionStatus.PUBLISHED, null));
        }
    }
}
