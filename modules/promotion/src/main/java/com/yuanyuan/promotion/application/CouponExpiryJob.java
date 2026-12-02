package com.yuanyuan.promotion.application;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.events.promotion.CouponExpiring;
import com.yuanyuan.promotion.infrastructure.CouponMapper;
import com.yuanyuan.promotion.infrastructure.CouponRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 券到期（专题“超时与定时任务”：截止以业务字段 valid_to 为准，读时判定 + 扫表兜底）：每小时
 * <ol>
 *   <li>把 valid_to 已过的 AVAILABLE 券置为 EXPIRED（读侧已按 valid_to 判定，这里只是让状态与列表一致）</li>
 *   <li>对 3 天内到期、未提醒过的券发 CouponExpiring（expiring_notified_at 去重，同事务发布）</li>
 * </ol>
 */
@Component
@Profile("worker")
class CouponExpiryJob {

    static final String NAME = "promotion.coupon-expiry";
    static final Duration REMIND_BEFORE = Duration.ofDays(3);
    static final int BATCH = 500;

    private final CouponMapper coupons;
    private final PromotionCatalog catalog;
    private final ApplicationEventPublisher events;
    private final JobHeartbeat heartbeat;
    private final TransactionTemplate tx;
    private final Clock clock;

    CouponExpiryJob(
            CouponMapper coupons,
            PromotionCatalog catalog,
            ApplicationEventPublisher events,
            JobHeartbeat heartbeat,
            PlatformTransactionManager txm,
            Clock clock) {
        this.coupons = coupons;
        this.catalog = catalog;
        this.events = events;
        this.heartbeat = heartbeat;
        this.tx = new TransactionTemplate(txm);
        this.clock = clock;
    }

    @Scheduled(cron = "0 7 * * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        sweep();
        heartbeat.success(NAME);
    }

    /** @return [过期条数, 提醒条数] */
    int[] sweep() {
        Instant now = clock.instant();
        LocalDateTime t = PromoSupport.ldt(now);
        int expired = 0;
        int n;
        do {
            n = coupons.expireBatch(t, BATCH);
            expired += n;
        } while (n == BATCH);
        int reminded = 0;
        List<CouponRow> soon;
        do {
            soon = coupons.expiringSoon(t, PromoSupport.ldt(now.plus(REMIND_BEFORE)), BATCH);
            Map<Long, CouponTemplateRow> tpl =
                    catalog.templatesById(soon.stream().map(c -> c.templateId).collect(Collectors.toSet()));
            for (CouponRow c : soon) {
                Integer done = tx.execute(s -> {
                    if (coupons.markExpiringNotified(c.id, t) == 0) {
                        return 0;
                    }
                    CouponTemplateRow template = tpl.get(c.templateId);
                    events.publishEvent(new CouponExpiring(
                            DomainEvent.newEventId(),
                            String.valueOf(c.id),
                            now,
                            c.id,
                            c.buyerId,
                            template == null ? "Coupon" : template.name,
                            PromoSupport.instant(c.validTo),
                            c.source,
                            BizCoded.NONE));
                    return 1;
                });
                reminded += done == null ? 0 : done;
            }
        } while (soon.size() == BATCH);
        return new int[] {expired, reminded};
    }
}
