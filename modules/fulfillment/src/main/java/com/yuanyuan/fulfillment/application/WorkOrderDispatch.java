package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.fulfillment.WorkOrderDispatched;
import com.yuanyuan.events.fulfillment.WorkOrderReassigned;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.fulfillment.application.WorkOrderStore.Actor;
import com.yuanyuan.fulfillment.infrastructure.ServiceCapacitySlotRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceProviderRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceTechnicianRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import org.springframework.stereotype.Component;

/**
 * 服务工单（履约“上门服务履约”）：派单与改派：自动派单、运营手工派单、技师爽约或资质失效时换服务方。
 *
 * <p>写操作按 version 条件更新，影响 0 行即并发冲突（FUL_WORK_ORDER_STATE）；事务由调用方（{@link ServiceAppointmentService} 等）提供。
 */
@Component
class WorkOrderDispatch {

    private final WorkOrderStore store;
    private final WorkOrderViews views;
    private final ServiceSlots slots;
    private final FulfillmentStore s;

    WorkOrderDispatch(WorkOrderStore store, WorkOrderViews views, ServiceSlots slots, FulfillmentStore s) {
        this.store = store;
        this.views = views;
        this.slots = slots;
        this.s = s;
    }

    /** 自动派单：服务方由时段定，资质有效且未被售后暂停才派；否则留在 SCHEDULED 由派单任务重试或转人工待办。 */
    boolean tryDispatch(ServiceWorkOrderRow r, Actor actor) {
        if (WorkOrderStore.status(r) != WorkOrderStatus.SCHEDULED || r.holdBizNo != null || r.providerId == null) {
            return false;
        }
        ServiceProviderRow p = slots.providers.selectById(r.providerId);
        if (p == null
                || !ServiceSlots.ACTIVE.equals(p.status)
                || !slots.licensesValid(p.id, r.serviceState, WorkOrderStore.licenses(r))) {
            return false;
        }
        markDispatched(r, p.id, r.technicianId, actor, "Auto");
        return true;
    }

    private void markDispatched(ServiceWorkOrderRow r, long providerId, Long technicianId, Actor actor, String remark) {
        String from = r.status;
        r.providerId = providerId;
        r.technicianId = technicianId;
        r.status = WorkOrderStatus.DISPATCHED.name();
        store.save(r);
        store.log(r, from, "DISPATCH", actor, null, remark);
        for (ServiceWorkOrderRow c : store.companions(r.workOrderNo)) {
            if (WorkOrderStore.status(c) == WorkOrderStatus.SCHEDULED) {
                String cf = c.status;
                c.providerId = providerId;
                c.technicianId = technicianId;
                c.windowStart = r.windowStart;
                c.windowEnd = r.windowEnd;
                c.timeZone = r.timeZone;
                c.status = WorkOrderStatus.DISPATCHED.name();
                store.save(c);
                store.log(c, cf, "DISPATCH", actor, null, "Combined with " + r.workOrderNo);
            }
        }
        s.publish(new WorkOrderDispatched(
                DomainEvent.newEventId(),
                r.workOrderNo,
                s.now(),
                r.orderNo,
                r.buyerId,
                providerId,
                technicianId,
                s.bizCodeOf(r.orderNo)));
    }

    /** 运营手工派单或改派：可换服务方（换到该服务方同日同窗时段；无时段时只记服务方，产能由运营线下协调）。 */
    WorkOrderView manualDispatch(ServiceWorkOrderRow r, long providerId, Long technicianId, Actor actor) {
        WorkOrderStatus st = WorkOrderStore.status(r);
        if ((st != WorkOrderStatus.SCHEDULED && st != WorkOrderStatus.DISPATCHED)
                || r.holdBizNo != null
                || r.combinedWith != null) {
            throw WorkOrderStore.stateError();
        }
        ServiceProviderRow p = slots.providers.selectById(providerId);
        if (p == null) {
            throw new BizException(FulfillmentError.FUL_PROVIDER_NOT_FOUND);
        }
        if (!ServiceSlots.ACTIVE.equals(p.status)
                || !slots.licensesValid(providerId, r.serviceState, WorkOrderStore.licenses(r))) {
            throw new BizException(FulfillmentError.FUL_LICENSE_INVALID);
        }
        if (technicianId != null) {
            requireTechnician(providerId, technicianId, r);
        }
        if (r.providerId == null || !r.providerId.equals(providerId)) {
            moveSlot(r, providerId);
        }
        if (st == WorkOrderStatus.DISPATCHED) {
            String from = r.status;
            r.providerId = providerId;
            r.technicianId = technicianId;
            store.save(r);
            store.log(r, from, "REASSIGN", actor, null, "Manual");
            syncCompanions(r, actor);
            s.publish(new WorkOrderDispatched(
                    DomainEvent.newEventId(),
                    r.workOrderNo,
                    s.now(),
                    r.orderNo,
                    r.buyerId,
                    providerId,
                    technicianId,
                    s.bizCodeOf(r.orderNo)));
        } else {
            markDispatched(r, providerId, technicianId, actor, "Manual");
        }
        return views.view(r);
    }

    private void moveSlot(ServiceWorkOrderRow r, long providerId) {
        if (r.scheduledDate == null) {
            return;
        }
        ServiceCapacitySlotRow target = slots.slots.selectOne(new QueryWrapper<ServiceCapacitySlotRow>()
                .eq("provider_id", providerId)
                .eq("service_date", r.scheduledDate)
                .eq("window_code", r.windowCode));
        store.releaseBooked(r);
        if (target != null && slots.slots.book(target.id) == 1) {
            r.slotId = target.id;
            store.applyWindow(r, target);
        } else {
            r.slotId = null;
        }
    }

    /** 技师须属于该服务方、在职、有该服务技能，所需技师级资质（EPA 608）有效。 */
    void requireTechnician(long providerId, long technicianId, ServiceWorkOrderRow r) {
        ServiceTechnicianRow t = store.technicians.selectById(technicianId);
        if (t == null || !t.providerId.equals(providerId) || !"ACTIVE".equals(t.status)) {
            throw new BizException(FulfillmentError.FUL_LICENSE_INVALID);
        }
        if (WorkOrderStore.licenses(r).contains("EPA_608")) {
            boolean ok = slots.licenses.selectCount(
                            new QueryWrapper<com.yuanyuan.fulfillment.infrastructure.ProviderLicenseRow>()
                                    .eq("technician_id", technicianId)
                                    .eq("license_type", "EPA_608")
                                    .in("status", ServiceSlots.VALID, ServiceSlots.EXPIRING)
                                    .ge("valid_to", slots.today()))
                    > 0;
            if (!ok) {
                throw new BizException(FulfillmentError.FUL_LICENSE_INVALID);
            }
        }
    }

    /**
     * 技师爽约或资质失效：不进 FAILED。优先换同日同窗有余量的其他服务方并派单；没有则留在 SCHEDULED、清空服务方转人工（WorkOrderReassigned.manual）。
     */
    void reassign(ServiceWorkOrderRow r, String reason, Actor actor) {
        WorkOrderStatus st = WorkOrderStore.status(r);
        if (st != WorkOrderStatus.SCHEDULED && st != WorkOrderStatus.DISPATCHED && st != WorkOrderStatus.IN_PROGRESS) {
            throw WorkOrderStore.stateError();
        }
        String from = r.status;
        Long old = r.providerId;
        ServiceCapacitySlotRow target = null;
        if (r.scheduledDate != null) {
            for (ServiceSlots.Candidate c :
                    slots.candidates(r.serviceZip, r.serviceState, r.serviceType, WorkOrderStore.licenses(r))) {
                if (c.provider().id.equals(old)) {
                    continue;
                }
                ServiceCapacitySlotRow x = slots.slots.selectOne(new QueryWrapper<ServiceCapacitySlotRow>()
                        .eq("provider_id", c.provider().id)
                        .eq("service_date", r.scheduledDate)
                        .eq("window_code", r.windowCode));
                if (x != null && slots.slots.book(x.id) == 1) {
                    target = x;
                    break;
                }
            }
        }
        store.releaseBooked(r);
        r.technicianId = null;
        r.reassignCount = r.reassignCount + 1;
        r.status = WorkOrderStatus.SCHEDULED.name();
        r.startedAt = null;
        if (target != null) {
            r.providerId = target.providerId;
            r.slotId = target.id;
            store.applyWindow(r, target);
        } else {
            r.providerId = null;
            r.slotId = null;
        }
        store.save(r);
        store.log(r, from, "REASSIGN", actor, null, reason);
        syncCompanions(r, actor);
        s.publish(new WorkOrderReassigned(
                DomainEvent.newEventId(),
                r.workOrderNo,
                s.now(),
                r.orderNo,
                r.buyerId,
                reason,
                r.reassignCount,
                target == null,
                s.bizCodeOf(r.orderNo)));
        if (target != null) {
            tryDispatch(r, Actor.SYSTEM);
        }
    }

    private void syncCompanions(ServiceWorkOrderRow r, Actor actor) {
        for (ServiceWorkOrderRow c : store.companions(r.workOrderNo)) {
            if (WorkOrderStore.status(c).terminal()) {
                continue;
            }
            String cf = c.status;
            c.providerId = r.providerId;
            c.technicianId = r.technicianId;
            c.scheduledDate = r.scheduledDate;
            c.windowCode = r.windowCode;
            c.windowStart = r.windowStart;
            c.windowEnd = r.windowEnd;
            c.timeZone = r.timeZone;
            c.status = r.status;
            store.save(c);
            store.log(c, cf, "REASSIGN", actor, null, "Combined with " + r.workOrderNo);
        }
    }
}
