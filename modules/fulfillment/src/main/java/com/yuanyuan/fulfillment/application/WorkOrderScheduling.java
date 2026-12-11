package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.events.fulfillment.WorkOrderReassigned;
import com.yuanyuan.events.fulfillment.WorkOrderScheduled;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.fulfillment.application.WorkOrderStore.Actor;
import com.yuanyuan.fulfillment.domain.WorkOrderRules;
import com.yuanyuan.fulfillment.infrastructure.ServiceCapacitySlotRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * 服务工单（履约“上门服务履约”）：预约与改约：占用时段写入工单、主商品签收后开放预约、服务地址变更后重新预约。
 *
 * <p>写操作按 version 条件更新，影响 0 行即并发冲突（FUL_WORK_ORDER_STATE）；事务由调用方（{@link ServiceAppointmentService} 等）提供。
 */
@Component
class WorkOrderScheduling {

    private final WorkOrderStore store;
    private final WorkOrderViews views;
    private final WorkOrderDispatch dispatch;
    private final ServiceSlots slots;
    private final FulfillmentStore s;

    WorkOrderScheduling(
            WorkOrderStore store,
            WorkOrderViews views,
            WorkOrderDispatch dispatch,
            ServiceSlots slots,
            FulfillmentStore s) {
        this.store = store;
        this.views = views;
        this.dispatch = dispatch;
        this.slots = slots;
        this.s = s;
    }

    /** 把时段写入工单（产能已占）：→ SCHEDULED，发 WorkOrderScheduled，然后尝试自动派单。从属工单同步。 */
    void applySlot(
            ServiceWorkOrderRow r,
            ServiceCapacitySlotRow slot,
            String holdNo,
            boolean reschedule,
            Actor actor,
            String requestId) {
        String from = r.status;
        String tz = slots.timeZone(slot.providerId, r.serviceType);
        Long previousProvider = r.providerId;
        r.providerId = slot.providerId;
        if (!slot.providerId.equals(previousProvider)) {
            r.technicianId = null;
        }
        r.slotId = slot.id;
        r.holdNo = holdNo;
        store.applyWindow(r, slot);
        r.status = WorkOrderStatus.SCHEDULED.name();
        r.visitRemindedAt = null;
        r.scheduleDueAt = null;
        r.expireAt = null;
        if (reschedule) {
            r.rescheduleCount = r.rescheduleCount + 1;
        }
        store.save(r);
        store.log(
                r,
                from,
                reschedule ? "RESCHEDULE" : "SCHEDULE",
                actor,
                requestId,
                slot.serviceDate + " " + slot.windowCode);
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
            c.status = WorkOrderStatus.SCHEDULED.name();
            c.scheduleDueAt = null;
            c.expireAt = null;
            store.save(c);
            store.log(c, cf, "SCHEDULE", actor, null, "Combined with " + r.workOrderNo);
        }
        s.publish(new WorkOrderScheduled(
                DomainEvent.newEventId(),
                r.workOrderNo,
                s.now(),
                r.orderNo,
                r.buyerId,
                r.itemId,
                slot.serviceDate,
                slot.windowCode,
                tz,
                reschedule,
                r.serviceType,
                s.bizCodeOf(r.orderNo)));
        dispatch.tryDispatch(r, Actor.SYSTEM);
    }

    /** 买家或运营预约 / 改约；byOps 不受 24 小时限制。 */
    WorkOrderView schedule(ServiceWorkOrderRow r, long slotId, Actor actor, String requestId, boolean byOps) {
        if (store.replayed(r.workOrderNo, requestId)) {
            return views.view(r);
        }
        WorkOrderStatus st = WorkOrderStore.status(r);
        boolean reschedule = st == WorkOrderStatus.SCHEDULED || st == WorkOrderStatus.DISPATCHED;
        WorkOrderRules.Facts f = WorkOrderStore.facts(r);
        if (r.combinedWith != null || r.holdBizNo != null || !(reschedule || st == WorkOrderStatus.PENDING_SCHEDULE)) {
            throw WorkOrderStore.stateError();
        }
        if (!byOps) {
            if (reschedule && !WorkOrderRules.reschedulable(f, s.now())) {
                throw new BizException(FulfillmentError.FUL_RESCHEDULE_TOO_LATE);
            }
            if (!reschedule && !WorkOrderRules.bookable(f)) {
                throw WorkOrderStore.stateError();
            }
        }
        requireSlotEligible(r, slotId);
        if (r.slotId != null && r.slotId == slotId && reschedule) {
            return views.view(r);
        }
        if (slots.slots.book(slotId) == 0) {
            throw new BizException(FulfillmentError.FUL_SLOT_FULL);
        }
        store.releaseBooked(r);
        applySlot(r, slots.slot(slotId), null, reschedule, actor, requestId);
        return views.view(r);
    }

    /** 时段须属于本工单可选范围（同一查询判定）。 */
    private void requireSlotEligible(ServiceWorkOrderRow r, long slotId) {
        ServiceCapacitySlotRow slot = slots.slot(slotId);
        boolean ok = slots.candidates(r.serviceZip, r.serviceState, r.serviceType, WorkOrderStore.licenses(r)).stream()
                .anyMatch(c -> c.provider().id.equals(slot.providerId));
        if (!ok) {
            throw new BizException(FulfillmentError.FUL_SERVICE_NOT_COVERED);
        }
        if (slot.serviceDate.isBefore(slots.today())) {
            throw new BizException(FulfillmentError.FUL_SLOT_FULL);
        }
    }

    /** 主商品全部签收（OrderDelivered 同事务）：签收后预约的工单开放预约、开始计提醒与 60 天期限。 */
    List<ServiceWorkOrderRow> onGoodsDelivered(String orderNo, Instant at) {
        List<ServiceWorkOrderRow> opened = new ArrayList<>();
        for (ServiceWorkOrderRow r : store.ofOrder(orderNo)) {
            if (r.goodsDeliveredAt != null || WorkOrderStore.status(r).terminal()) {
                continue;
            }
            r.goodsDeliveredAt = FulfillmentStore.ldt(at);
            if (WorkOrderStore.status(r) == WorkOrderStatus.PENDING_SCHEDULE && r.combinedWith == null) {
                store.resetScheduleClock(r, at);
                opened.add(r);
            }
            store.save(r);
        }
        return opened;
    }

    /** 服务地址变更：更新未终结工单；邮编变化且已约时段的释放时段回到待预约。 */
    void updateAddress(String orderNo, PostalAddressDto to, String email) {
        byte[] enc = s.encrypt(to, email);
        for (ServiceWorkOrderRow r : store.ofOrder(orderNo)) {
            WorkOrderStatus st = WorkOrderStore.status(r);
            if (st.terminal()) {
                continue;
            }
            if (st == WorkOrderStatus.IN_PROGRESS) {
                throw WorkOrderStore.stateError();
            }
            boolean zipChanged = !to.zip().equals(r.serviceZip);
            String from = r.status;
            r.addressSnapshot = enc;
            r.serviceZip = to.zip();
            r.serviceState = to.state() == null ? null : to.state().toUpperCase(Locale.ROOT);
            if (zipChanged && st != WorkOrderStatus.PENDING_SCHEDULE) {
                if (r.combinedWith == null) {
                    store.releaseBooked(r);
                }
                store.clearSlot(r);
                r.providerId = null;
                r.technicianId = null;
                r.status = WorkOrderStatus.PENDING_SCHEDULE.name();
                if (r.combinedWith == null
                        && (ServiceType.valueOf(r.serviceType).deliveredByProvider() || r.goodsDeliveredAt != null)) {
                    store.resetScheduleClock(r, s.now());
                }
            }
            store.save(r);
            store.log(
                    r, from, "ADDRESS_CHANGED", Actor.SYSTEM, null, zipChanged ? "Zip changed, rebook required" : null);
            if (zipChanged && st != WorkOrderStatus.PENDING_SCHEDULE && r.combinedWith == null) {
                s.publish(new WorkOrderReassigned(
                        DomainEvent.newEventId(),
                        r.workOrderNo,
                        s.now(),
                        r.orderNo,
                        r.buyerId,
                        "ADDRESS_CHANGED",
                        r.reassignCount,
                        false,
                        s.bizCodeOf(r.orderNo)));
            }
        }
    }
}
