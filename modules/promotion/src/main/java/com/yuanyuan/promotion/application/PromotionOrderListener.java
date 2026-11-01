package com.yuanyuan.promotion.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 营销“与交易的协作”4、5：支付成功消费 OrderPaid（锁定 → 已使用），关单消费 OrderClosed（释放）。监听器自带新事务，按 eventId 去重。
 * 占用按父单登记而事件按子单发：markUsed 幂等；只有未付关单才释放（已付后关单属于退款路径，迭代 3 随 onRefund 处理）。
 */
@Component
class PromotionOrderListener {

    private final PromotionCalcApi promotion;
    private final ConsumedEventGuard guard;

    PromotionOrderListener(PromotionCalcApi promotion, ConsumedEventGuard guard) {
        this.promotion = promotion;
        this.guard = guard;
    }

    @ApplicationModuleListener
    void on(OrderPaid event) {
        if (guard.firstTime(event.eventId(), "promotion.markUsed")) {
            promotion.markUsed(event.parentOrderNo());
        }
    }

    @ApplicationModuleListener
    void on(OrderClosed event) {
        if (!event.wasPaid() && guard.firstTime(event.eventId(), "promotion.release")) {
            promotion.release(event.parentOrderNo());
        }
    }
}
