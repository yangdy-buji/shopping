package com.yuanyuan.promotion.application;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.promotion.BudgetAlert;
import com.yuanyuan.events.promotion.PromotionChanged;
import com.yuanyuan.promotion.api.PromotionStatus;
import com.yuanyuan.promotion.domain.BudgetRef;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.PromoCodeMapper;
import com.yuanyuan.promotion.infrastructure.PromoCodeRow;
import com.yuanyuan.promotion.infrastructure.PromotionMapper;
import com.yuanyuan.promotion.infrastructure.PromotionRow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 营销预算（设计“并发控制”）：活动、券模板、通用码的 used_amount 一律条件更新，影响 0 行即用尽；用到 80% 发 BudgetAlert，
 * 用尽（100%）发 BudgetAlert 并把活动或券模板置为 PAUSED（通用码置 DISABLED 由运营一键停用，这里只告警）。告警档只升不降，避免重复告警。
 */
@Component
class BudgetLedger {

    private final PromotionMapper promotions;
    private final CouponTemplateMapper templates;
    private final PromoCodeMapper codes;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    BudgetLedger(
            PromotionMapper promotions,
            CouponTemplateMapper templates,
            PromoCodeMapper codes,
            ApplicationEventPublisher events,
            Clock clock) {
        this.promotions = promotions;
        this.templates = templates;
        this.codes = codes;
        this.events = events;
        this.clock = clock;
    }

    /** 占用预算；返回 false 表示预算不足（调用方按锁定失败处理）。 */
    boolean consume(BudgetRef refType, long id, BigDecimal amount) {
        if (amount.signum() <= 0) {
            return true;
        }
        LocalDateTime now = PromoSupport.ldt(clock.instant());
        switch (refType) {
            case PROMOTION -> {
                if (promotions.addUsed(id, amount, now) == 0) {
                    return false;
                }
                PromotionRow r = promotions.selectById(id);
                alert(
                        refType,
                        id,
                        r.budget,
                        r.usedAmount,
                        r.currency,
                        pct -> promotions.raiseAlert(id, pct, now),
                        () -> {
                            if (promotions.pause(id, now) > 0) {
                                events.publishEvent(new PromotionChanged(
                                        DomainEvent.newEventId(),
                                        String.valueOf(id),
                                        clock.instant(),
                                        id,
                                        r.type,
                                        PromotionStatus.PAUSED.name(),
                                        List.of(),
                                        List.of(),
                                        true,
                                        List.of(),
                                        List.of(),
                                        BizCoded.NONE));
                            }
                        });
            }
            case COUPON_TEMPLATE -> {
                if (templates.addUsed(id, amount, now) == 0) {
                    return false;
                }
                CouponTemplateRow t = templates.selectById(id);
                alert(
                        refType,
                        id,
                        t.budget,
                        t.usedAmount,
                        t.currency,
                        pct -> templates.raiseAlert(id, pct, now),
                        () -> templates.pause(id, now));
            }
            case PROMO_CODE -> {
                if (codes.addUsed(id, amount, now) == 0) {
                    return false;
                }
                PromoCodeRow c = codes.selectById(id);
                alert(
                        refType,
                        id,
                        c.budget,
                        c.usedAmount,
                        SiteContext.currencyCode(),
                        pct -> codes.raiseAlert(id, pct, now),
                        () -> {});
            }
        }
        return true;
    }

    /** 关单释放时回减（退款不回减，设计“预算：退款不返还活动预算”）。 */
    void giveBack(BudgetRef refType, long id, BigDecimal amount) {
        if (amount.signum() <= 0) {
            return;
        }
        LocalDateTime now = PromoSupport.ldt(clock.instant());
        switch (refType) {
            case PROMOTION -> promotions.subUsed(id, amount, now);
            case COUPON_TEMPLATE -> templates.subUsed(id, amount, now);
            case PROMO_CODE -> codes.subUsed(id, amount, now);
        }
    }

    private void alert(
            BudgetRef refType,
            long id,
            BigDecimal budget,
            BigDecimal used,
            String currency,
            java.util.function.IntUnaryOperator raise,
            Runnable onExhausted) {
        if (budget == null || budget.signum() <= 0) {
            return;
        }
        int percent = used.multiply(BigDecimal.valueOf(100))
                .divide(budget, 0, RoundingMode.DOWN)
                .intValue();
        int level = percent >= 100 ? 100 : percent >= 80 ? 80 : 0;
        if (level == 0 || raise.applyAsInt(level) == 0) {
            return;
        }
        Money b = PromoSupport.money(budget, currency);
        events.publishEvent(new BudgetAlert(
                DomainEvent.newEventId(),
                refType.name() + ":" + id,
                clock.instant(),
                refType.name(),
                id,
                b,
                PromoSupport.money(used, currency),
                Math.min(percent, 100),
                BizCoded.NONE));
        if (level == 100) {
            onExhausted.run();
        }
    }
}
