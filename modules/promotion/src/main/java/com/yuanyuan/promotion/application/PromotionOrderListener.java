package com.yuanyuan.promotion.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.PromoKind;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.api.PromotionCalcApi.LineAllocation;
import com.yuanyuan.promotion.infrastructure.PromotionRefundMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 营销“与交易的协作”4–6：OrderPaid（锁定 → 已使用，并记下父单订单行）、未付 OrderClosed（释放）、AftersaleRefunded（onRefund）。
 * 监听器自带新事务，按 eventId 去重。AftersaleRefunded 不带“整父单 GOODS 行已退完”，营销不能调用交易：按 OrderPaid 记录的订单行累计已退数量
 * 自行判定（变更 iteration-3 #64）。
 */
@Component
class PromotionOrderListener {

    private static final Set<String> PROMO_COMPONENTS = Set.of("ORDER_PROMO", "COUPON", "GIFT_PROMO", "SHIPPING_PROMO");

    private final PromotionCalcApi promotion;
    private final PromotionCalcService service;
    private final PromotionRefundMapper refunds;
    private final ConsumedEventGuard guard;
    private final Clock clock;

    PromotionOrderListener(
            PromotionCalcApi promotion,
            PromotionCalcService service,
            PromotionRefundMapper refunds,
            ConsumedEventGuard guard,
            Clock clock) {
        this.promotion = promotion;
        this.service = service;
        this.refunds = refunds;
        this.guard = guard;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(OrderPaid event) {
        if (!guard.firstTime(event.eventId(), "promotion.markUsed")) {
            return;
        }
        promotion.markUsed(event.parentOrderNo());
        if (event.lines() != null && service.hasUsage(event.parentOrderNo())) {
            LocalDateTime now = PromoSupport.ldt(clock.instant());
            for (OrderLineBrief l : event.lines()) {
                refunds.insertItem(
                        l.itemId(),
                        event.parentOrderNo(),
                        l.orderNo(),
                        l.itemType(),
                        l.quantity().value(),
                        now);
            }
        }
    }

    @ApplicationModuleListener
    void on(OrderClosed event) {
        if (!event.wasPaid() && guard.firstTime(event.eventId(), "promotion.release")) {
            promotion.release(event.parentOrderNo());
        }
    }

    @ApplicationModuleListener
    void on(AftersaleRefunded event) {
        // 事件异步投递不保序：退款先于 OrderPaid 到达时（冷静期极速退款、OrderPaid 重投）占用还是 LOCKED、订单行也没登记，
        // 直接处理会跳过返券与赔付券补发且不再重入。抛错回滚（消费记录一并回滚），交事件发布登记退避重投（全局 review 2026-12-19 C-03）
        if (service.awaitingMarkUsed(event.parentOrderNo())) {
            throw new IllegalStateException(
                    "promotion usage not marked used yet, retry refund later: parent=" + event.parentOrderNo());
        }
        if (!guard.firstTime(event.eventId(), "promotion.onRefund") || !service.hasUsage(event.parentOrderNo())) {
            return;
        }
        LocalDateTime now = PromoSupport.ldt(clock.instant());
        List<LineAllocation> refunded = new ArrayList<>();
        if (event.items() != null) {
            for (RefundedItem item : event.items()) {
                if (item.quantity() != null) {
                    refunds.addRefunded(item.itemId(), item.quantity().value(), now);
                }
                collect(refunded, String.valueOf(item.itemId()), item.splits());
            }
        }
        collect(refunded, "freight", event.freightSplits());
        int goods = refunds.goodsCount(event.parentOrderNo());
        boolean whole = goods > 0 && refunds.remainingGoods(event.parentOrderNo()) == 0;
        promotion.onRefund(new PromotionCalcApi.RefundNotice(
                event.parentOrderNo(), event.aftersaleNo(), whole, refunded, event.bizCode()));
    }

    private static void collect(List<LineAllocation> out, String key, List<RefundSplitBrief> splits) {
        if (splits == null) {
            return;
        }
        for (RefundSplitBrief s : splits) {
            if (!PROMO_COMPONENTS.contains(s.component())
                    || s.sourceId() == null
                    || s.sourceId().isBlank()) {
                continue;
            }
            long refId;
            try {
                refId = Long.parseLong(s.sourceId());
            } catch (NumberFormatException e) {
                continue;
            }
            out.add(new LineAllocation(
                    key,
                    PromoKind.valueOf(s.component()),
                    null,
                    refId,
                    s.amount().negate().max(s.amount()),
                    s.bearer() == null ? null : Bearer.valueOf(s.bearer()),
                    null));
        }
    }
}
