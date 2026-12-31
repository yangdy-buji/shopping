package com.yuanyuan.growth.application;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.growth.infrastructure.GroupSaleRepository;
import java.util.Optional;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 群选订单的付款与退款（cn-#168）：只处理已归到群的子单，其余直接返回、不登记消费。测试单不算。
 * 归因在提交订单返回后写入；应付为 0 的订单可能先付款后归因，这时不计入统计。
 */
@Component
class GroupSaleOrderListener {

    static final String CONSUMER = "growth.group-sale";

    private final GroupSaleRepository repo;
    private final ConsumedEventGuard guard;

    GroupSaleOrderListener(GroupSaleRepository repo, ConsumedEventGuard guard) {
        this.repo = repo;
        this.guard = guard;
    }

    @ApplicationModuleListener
    void on(OrderPaid e) {
        if (e.testOrder() || repo.orderPaid(e.bizNo()).isEmpty() || !guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        repo.markPaid(
                e.bizNo(),
                e.payAmount().amount(),
                e.payAmount().currency().getCurrencyCode(),
                PostViews.utc(e.paidAt()));
        if (e.lines() == null) {
            return;
        }
        for (OrderLineBrief l : e.lines()) {
            if ("GOODS".equals(l.itemType())) {
                repo.insertLine(l.itemId(), e.bizNo(), l.title(), l.quantity().value());
            }
        }
    }

    @ApplicationModuleListener
    void on(AftersaleRefunded e) {
        if (e.testOrder()) {
            return;
        }
        Optional<Boolean> paid = repo.orderPaid(e.orderNo());
        if (paid.isEmpty()) {
            return;
        }
        if (!paid.get()) {
            // 事件不保序：退款先到时抛错，由发布登记稍后重投
            throw new IllegalStateException("group sale order not marked paid yet, retry refund later: " + e.orderNo());
        }
        if (!guard.firstTime(e.eventId(), CONSUMER)) {
            return;
        }
        repo.addRefund(e.orderNo(), e.refundTotal().amount());
        if (e.items() == null) {
            return;
        }
        for (RefundedItem i : e.items()) {
            if ("GOODS".equals(i.itemType()) && i.quantity() != null) {
                repo.addRefundedQuantity(i.itemId(), i.quantity().value());
            }
        }
    }
}
