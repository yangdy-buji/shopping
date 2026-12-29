package com.yuanyuan.merchant.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.merchant.SellerProfileReviewDue;
import com.yuanyuan.events.merchant.SellerSuspended;
import com.yuanyuan.merchant.api.MerchantError;
import com.yuanyuan.merchant.api.SellerOnboardingApi.ProfileReview;
import com.yuanyuan.merchant.api.SellerStatus;
import com.yuanyuan.merchant.infrastructure.SellerApplicationMapper;
import com.yuanyuan.merchant.infrastructure.SellerApplicationRow;
import com.yuanyuan.merchant.infrastructure.SellerMapper;
import com.yuanyuan.merchant.infrastructure.SellerRow;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 商家资料定期复核（iteration-5 #1069）：美国站每年一次（INFORM 法案），中国站每半年一次（网络交易监督管理办法）。
 *
 * <ul>
 *   <li>到期前 30 天与到期当天各提醒一次；到期提醒发出满 10 天仍没确认，暂停经营并下架商品
 *   <li>商家确认“没有变化”，或提交新资料并审核通过，都算完成；资料正在审核的不暂停
 * </ul>
 */
@Component
class ProfileReviewService {

    static final String OPERATOR = "OPERATOR";
    static final String PROFILE_REVIEW = "PROFILE_REVIEW";
    static final int REMIND_DAYS = 30;
    static final int GRACE_DAYS = 10;

    private static final Logger log = LoggerFactory.getLogger(ProfileReviewService.class);

    private final SellerMapper sellers;
    private final SellerApplicationMapper applications;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final int periodDays;

    ProfileReviewService(
            SellerMapper sellers,
            SellerApplicationMapper applications,
            ApplicationEventPublisher events,
            TransactionTemplate tx,
            Clock clock,
            @Value("${shop.seller.profile-review-days:365}") int periodDays) {
        this.sellers = sellers;
        this.applications = applications;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
        this.periodDays = periodDays;
    }

    /** 是不是因资料逾期被暂停。 */
    static boolean overdue(SellerRow r) {
        return SellerStatus.SUSPENDED.equals(r.status) && PROFILE_REVIEW.equals(r.suspendReason);
    }

    ProfileReview confirm(SellerRow r) {
        if (r.profileConfirmedAt == null || pending(r.id)) {
            // 还没通过审核，或新资料正在审核：没有可以确认的内容
            throw new BizException(MerchantError.MERCHANT_SELLER_STATE);
        }
        boolean resume = overdue(r);
        int n = sellers.update(
                null,
                new UpdateWrapper<SellerRow>()
                        .eq("id", r.id)
                        .eq("status", r.status)
                        .set("profile_confirmed_at", now())
                        .set("profile_reminded_at", null)
                        .set(resume, "status", SellerStatus.ACTIVE)
                        .set(resume, "suspend_reason", null)
                        .set("updated_at", now()));
        if (n == 0) {
            throw new BizException(MerchantError.MERCHANT_SELLER_STATE);
        }
        return view(sellers.selectById(r.id)).orElseThrow();
    }

    Optional<ProfileReview> view(SellerRow r) {
        if (r.profileConfirmedAt == null) {
            return Optional.empty();
        }
        LocalDateTime due = r.profileConfirmedAt.plusDays(periodDays);
        return Optional.of(new ProfileReview(
                r.profileConfirmedAt.toInstant(ZoneOffset.UTC),
                due.toInstant(ZoneOffset.UTC),
                !now().isBefore(due.minusDays(REMIND_DAYS)),
                overdue(r)));
    }

    /** 每天跑一次。单个商家失败不影响其他商家。 */
    void run() {
        LocalDateTime from = now().minusDays(periodDays - REMIND_DAYS);
        for (SellerRow r : sellers.selectList(new QueryWrapper<SellerRow>()
                .eq("type", "THIRD_PARTY")
                .eq("status", SellerStatus.ACTIVE)
                .le("profile_confirmed_at", from)
                .orderByAsc("id"))) {
            try {
                tx.executeWithoutResult(st -> step(r));
            } catch (RuntimeException e) {
                log.error("profile review failed: seller={}", r.id, e);
            }
        }
    }

    private void step(SellerRow r) {
        LocalDateTime now = now();
        LocalDateTime due = r.profileConfirmedAt.plusDays(periodDays);
        boolean dueNoticeSent = r.profileRemindedAt != null && !r.profileRemindedAt.isBefore(due);
        if (dueNoticeSent) {
            if (!now.isBefore(r.profileRemindedAt.plusDays(GRACE_DAYS)) && !pending(r.id)) {
                suspend(r, now);
            }
            return;
        }
        if (r.profileRemindedAt != null && now.isBefore(due)) {
            return;
        }
        // 到期提醒晚发的，宽限从实际发出时算
        LocalDateTime suspendAt = (now.isBefore(due) ? due : now).plusDays(GRACE_DAYS);
        if (change(r, now, null) == 0) {
            return;
        }
        events.publishEvent(new SellerProfileReviewDue(
                DomainEvent.newEventId(),
                String.valueOf(r.id),
                clock.instant(),
                r.id,
                r.name,
                localDate(due),
                localDate(suspendAt)));
    }

    private void suspend(SellerRow r, LocalDateTime now) {
        if (change(r, r.profileRemindedAt, SellerStatus.SUSPENDED) == 0) {
            return;
        }
        log.warn("seller suspended, profile not confirmed in time: seller={}", r.id);
        events.publishEvent(
                new SellerSuspended(DomainEvent.newEventId(), String.valueOf(r.id), clock.instant(), r.id, r.name));
    }

    /** 期间商家确认过或运营改过状态的不动。 */
    private int change(SellerRow r, LocalDateTime remindedAt, String status) {
        return sellers.update(
                null,
                new UpdateWrapper<SellerRow>()
                        .eq("id", r.id)
                        .eq("status", SellerStatus.ACTIVE)
                        .eq("profile_confirmed_at", r.profileConfirmedAt)
                        .set("profile_reminded_at", remindedAt)
                        .set(status != null, "status", status)
                        .set(status != null, "suspend_reason", PROFILE_REVIEW)
                        .set("updated_at", now()));
    }

    private boolean pending(long sellerId) {
        return applications.selectCount(new QueryWrapper<SellerApplicationRow>()
                        .eq("seller_id", sellerId)
                        .eq("status", SellerOnboardingService.SUBMITTED))
                > 0;
    }

    private static LocalDate localDate(LocalDateTime utc) {
        return utc.atOffset(ZoneOffset.UTC)
                .atZoneSameInstant(SiteContext.businessZone())
                .toLocalDate();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
