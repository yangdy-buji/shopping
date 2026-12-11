package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.fulfillment.ProviderSuspended;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.fulfillment.infrastructure.ServiceProviderRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import java.util.List;
import org.springframework.stereotype.Component;

/** 服务方停派：运营手动停派与资质到期停派共用。不开事务，由调用方开。 */
@Component
class ServiceProviderSuspension {

    private final WorkOrderStore workOrders;
    private final WorkOrderDispatch dispatch;
    private final ServiceSlots slots;
    private final FulfillmentStore s;

    ServiceProviderSuspension(
            WorkOrderStore workOrders, WorkOrderDispatch dispatch, ServiceSlots slots, FulfillmentStore s) {
        this.workOrders = workOrders;
        this.dispatch = dispatch;
        this.slots = slots;
        this.s = s;
    }

    /** 停派：已派未开工的工单转人工改派（清空服务方、回 SCHEDULED），发 ProviderSuspended。 */
    int suspendInternal(ServiceProviderRow p, String reason) {
        if ("SUSPENDED".equals(p.status)) {
            return 0;
        }
        p.status = "SUSPENDED";
        p.suspendReason = reason;
        p.updatedAt = s.nowLdt();
        slots.providers.updateById(p);
        List<ServiceWorkOrderRow> affected = workOrders.orders.selectList(new QueryWrapper<ServiceWorkOrderRow>()
                .eq("provider_id", p.id)
                .in("status", WorkOrderStatus.SCHEDULED.name(), WorkOrderStatus.DISPATCHED.name())
                .isNull("combined_with"));
        for (ServiceWorkOrderRow r : affected) {
            dispatch.reassign(r, "PROVIDER_SUSPENDED", WorkOrderStore.Actor.SYSTEM);
        }
        s.publish(new ProviderSuspended(
                DomainEvent.newEventId(),
                String.valueOf(p.id),
                s.now(),
                p.id,
                reason,
                affected.size(),
                FulfillmentStore.NO_BIZ_CODE));
        return affected.size();
    }
}
