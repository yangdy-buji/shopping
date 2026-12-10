package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.WorkOrderScheduleOverdue;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import java.time.Instant;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** 主商品全部签收：签收后预约的工单开放预约（开始计 14 天提醒与 60 天期限），并发第一封“请预约”（迭代 6 切片 6A）。 */
@Component
class ServiceDeliveredListener {

    private final ConsumedEventGuard guard;
    private final WorkOrderStore workOrders;
    private final WorkOrderScheduling scheduling;
    private final FulfillmentStore s;

    ServiceDeliveredListener(
            ConsumedEventGuard guard, WorkOrderStore workOrders, WorkOrderScheduling scheduling, FulfillmentStore s) {
        this.guard = guard;
        this.workOrders = workOrders;
        this.scheduling = scheduling;
        this.s = s;
    }

    @ApplicationModuleListener
    void on(OrderDelivered e) {
        if (!guard.firstTime(e.eventId(), "fulfillment.serviceDelivered")) {
            return;
        }
        Instant at = e.deliveredAt() == null ? e.occurredAt() : e.deliveredAt();
        for (ServiceWorkOrderRow r : scheduling.onGoodsDelivered(e.orderNo(), at)) {
            s.publish(new WorkOrderScheduleOverdue(
                    DomainEvent.newEventId(),
                    r.workOrderNo,
                    s.now(),
                    r.orderNo,
                    r.buyerId,
                    0,
                    true,
                    workOrders.feePaid(r),
                    s.bizCodeOf(r.orderNo)));
        }
    }
}
