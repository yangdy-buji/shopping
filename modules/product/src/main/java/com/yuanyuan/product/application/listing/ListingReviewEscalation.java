package com.yuanyuan.product.application.listing;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.product.ListingReviewOverdue;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionStatus;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionMapper;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 发品审核超时告警（“超时与定时任务”ListingSubmission.escalateIfDue；切片 U4，变更 iteration-5 #274）：审核中且已过 review_deadline_at 的提交，
 * 每个只告警一次（条件更新 review_escalated_at），一批合并为一个事件、一封运营邮件。标记与事件同事务。超时本身不改变提交状态，
 * 工作台待办 LISTING_REVIEW_OVERDUE 读时判定，直到审核完成才消失。
 */
@Component
class ListingReviewEscalation {

    static final int BATCH = 200;
    static final int MAX_LISTED = 20;

    private final ListingSubmissionMapper submissions;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    ListingReviewEscalation(ListingSubmissionMapper submissions, ApplicationEventPublisher events, Clock clock) {
        this.submissions = submissions;
        this.events = events;
        this.clock = clock;
    }

    /** @return 本次告警的提交数 */
    @Transactional
    public int escalateDue() {
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        List<ListingSubmissionRow> due = submissions.selectList(new QueryWrapper<ListingSubmissionRow>()
                .eq("status", SubmissionStatus.IN_REVIEW.name())
                .le("review_deadline_at", now)
                .isNull("review_escalated_at")
                .orderByAsc("review_deadline_at")
                .last("LIMIT " + BATCH));
        List<String> escalated = new ArrayList<>();
        LocalDateTime oldest = null;
        for (ListingSubmissionRow r : due) {
            int n = submissions.update(
                    null,
                    new UpdateWrapper<ListingSubmissionRow>()
                            .set("review_escalated_at", now)
                            .eq("id", r.id)
                            .eq("status", SubmissionStatus.IN_REVIEW.name())
                            .isNull("review_escalated_at"));
            if (n == 1) {
                escalated.add(r.submissionNo);
                oldest = oldest == null ? r.reviewDeadlineAt : oldest;
            }
        }
        if (!escalated.isEmpty()) {
            events.publishEvent(new ListingReviewOverdue(
                    DomainEvent.newEventId(),
                    escalated.getFirst(),
                    clock.instant(),
                    escalated.size(),
                    List.copyOf(escalated.subList(0, Math.min(MAX_LISTED, escalated.size()))),
                    oldest.toInstant(ZoneOffset.UTC),
                    BizCoded.NONE));
        }
        return escalated.size();
    }
}
