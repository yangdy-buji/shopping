package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.fulfillment.PackageDelivered;
import com.yuanyuan.events.fulfillment.WorkOrderCancelled;
import com.yuanyuan.events.fulfillment.WorkOrderCompleted;
import com.yuanyuan.events.fulfillment.WorkOrderCreated;
import com.yuanyuan.events.fulfillment.WorkOrderDispatched;
import com.yuanyuan.events.fulfillment.WorkOrderFailed;
import com.yuanyuan.events.fulfillment.WorkOrderNoShow;
import com.yuanyuan.events.fulfillment.WorkOrderReassigned;
import com.yuanyuan.events.fulfillment.WorkOrderScheduled;
import com.yuanyuan.events.fulfillment.WorkOrderStarted;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentLineDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.SlotView;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofCommand;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.fulfillment.domain.ClaimStatus;
import com.yuanyuan.fulfillment.domain.FulfillmentOrderStatus;
import com.yuanyuan.fulfillment.domain.PackageVoidStatus;
import com.yuanyuan.fulfillment.domain.WorkOrderRules;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentItemMapper;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentItemRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageItemRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceCapacitySlotRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceProviderRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceTechnicianMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceTechnicianRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderLogMapper;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderLogRow;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderProofMapper;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderProofRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 服务工单的状态推进（履约“上门服务履约”；迭代 6 切片 6A）。所有写操作按 version 条件更新，影响 0 行即并发冲突（FUL_WORK_ORDER_STATE）；
 * 合并上门的从属工单（HAUL_AWAY，combined_with）跟随主工单同步推进，不占产能。事务由调用方（{@link ServiceAppointmentService} 等）提供。
 */
@Component
class WorkOrders {

    private static final Logger log = LoggerFactory.getLogger(WorkOrders.class);

    /** 操作人。 */
    record Actor(String type, String id) {
        static final Actor SYSTEM = new Actor("SYSTEM", "system");

        static Actor ops(long id) {
            return new Actor("OPS", String.valueOf(id));
        }

        static Actor buyer(long id) {
            return new Actor("BUYER", String.valueOf(id));
        }

        static Actor technician(long id) {
            return new Actor("TECHNICIAN", String.valueOf(id));
        }
    }

    static final String CANCEL_SCHEDULE_EXPIRED = "SCHEDULE_EXPIRED";
    static final String CANCEL_COMBINED = "COMBINED_CANCELLED";
    static final String PROVIDER_DELIVERY = "PROVIDER_DELIVERY";

    final ServiceWorkOrderMapper orders;
    final WorkOrderLogMapper logs;
    final WorkOrderProofMapper proofs;
    final ServiceTechnicianMapper technicians;
    final ServiceSlots slots;
    private final FulfillmentStore s;
    private final FulfillmentItemMapper items;
    private final ShipmentProgress progress;
    private final SysConfig config;
    private final ServiceProofFiles files;

    WorkOrders(
            ServiceWorkOrderMapper orders,
            WorkOrderLogMapper logs,
            WorkOrderProofMapper proofs,
            ServiceTechnicianMapper technicians,
            ServiceSlots slots,
            FulfillmentStore s,
            FulfillmentItemMapper items,
            ShipmentProgress progress,
            SysConfig config,
            ServiceProofFiles files) {
        this.orders = orders;
        this.logs = logs;
        this.proofs = proofs;
        this.technicians = technicians;
        this.slots = slots;
        this.s = s;
        this.items = items;
        this.progress = progress;
        this.config = config;
        this.files = files;
    }

    // ---------------------------------------------------------------- 读

    ServiceWorkOrderRow require(String workOrderNo) {
        ServiceWorkOrderRow r =
                orders.selectOne(new QueryWrapper<ServiceWorkOrderRow>().eq("work_order_no", workOrderNo));
        if (r == null) {
            throw new BizException(FulfillmentError.FUL_WORK_ORDER_NOT_FOUND);
        }
        return r;
    }

    List<ServiceWorkOrderRow> ofOrder(String orderNo) {
        return orders.selectList(
                new QueryWrapper<ServiceWorkOrderRow>().eq("order_no", orderNo).orderByAsc("id"));
    }

    private List<ServiceWorkOrderRow> companions(String workOrderNo) {
        return orders.selectList(new QueryWrapper<ServiceWorkOrderRow>().eq("combined_with", workOrderNo));
    }

    static WorkOrderStatus status(ServiceWorkOrderRow r) {
        return WorkOrderStatus.valueOf(r.status);
    }

    static WorkOrderRules.Facts facts(ServiceWorkOrderRow r) {
        return new WorkOrderRules.Facts(
                status(r),
                ServiceType.valueOf(r.serviceType),
                r.combinedWith != null,
                r.holdBizNo != null,
                r.goodsDeliveredAt != null,
                FulfillmentStore.instant(r.windowStart));
    }

    WorkOrderView view(ServiceWorkOrderRow r) {
        ServiceProviderRow p = r.providerId == null ? null : slots.providers.selectById(r.providerId);
        ServiceTechnicianRow t = r.technicianId == null ? null : technicians.selectById(r.technicianId);
        ZoneId zone = r.timeZone == null ? null : ZoneId.of(r.timeZone);
        WorkOrderRules.Facts f = facts(r);
        return new WorkOrderView(
                r.workOrderNo,
                r.orderNo,
                r.itemId,
                r.parentItemId,
                r.serviceType,
                r.title,
                new Quantity(r.quantity),
                r.status,
                r.scheduledDate,
                r.windowCode,
                r.windowStart == null || zone == null
                        ? null
                        : FulfillmentStore.instant(r.windowStart).atZone(zone).toLocalTime(),
                r.windowEnd == null || zone == null
                        ? null
                        : FulfillmentStore.instant(r.windowEnd).atZone(zone).toLocalTime(),
                r.timeZone,
                p == null ? null : p.name,
                t == null ? null : t.name,
                r.failReason,
                r.cancelReason,
                r.holdBizNo != null,
                WorkOrderRules.bookable(f),
                WorkOrderRules.reschedulable(f, s.now()),
                r.redoOf,
                r.combinedWith,
                r.deliveryNo,
                FulfillmentStore.instant(r.completedAt));
    }

    // ---------------------------------------------------------------- 写的基础

    /** 按 version 写回全部可变字段；影响 0 行即冲突。 */
    private void save(ServiceWorkOrderRow r) {
        int expected = r.version;
        r.version = expected + 1;
        r.updatedAt = s.nowLdt();
        int n = orders.update(
                r,
                new UpdateWrapper<ServiceWorkOrderRow>()
                        .eq("id", r.id)
                        .eq("version", expected)
                        // MyBatis-Plus 默认不写 null，可清空的字段显式置空
                        .set(r.providerId == null, "provider_id", null)
                        .set(r.technicianId == null, "technician_id", null)
                        .set(r.slotId == null, "slot_id", null)
                        .set(r.holdNo == null, "hold_no", null)
                        .set(r.scheduledDate == null, "scheduled_date", null)
                        .set(r.windowCode == null, "window_code", null)
                        .set(r.windowStart == null, "window_start", null)
                        .set(r.windowEnd == null, "window_end", null)
                        .set(r.holdBizNo == null, "hold_biz_no", null)
                        .set(r.scheduleDueAt == null, "schedule_due_at", null)
                        .set(r.expireAt == null, "expire_at", null)
                        .set(r.visitRemindedAt == null, "visit_reminded_at", null));
        if (n == 0) {
            r.version = expected;
            throw new BizException(FulfillmentError.FUL_WORK_ORDER_STATE);
        }
    }

    void log(ServiceWorkOrderRow r, String from, String action, Actor actor, String requestId, String remark) {
        WorkOrderLogRow l = new WorkOrderLogRow();
        l.id = s.ids.nextId();
        l.workOrderNo = r.workOrderNo;
        l.fromStatus = from;
        l.toStatus = r.status;
        l.action = action;
        l.operatorType = actor.type();
        l.operatorId = actor.id();
        l.requestId = requestId;
        l.remark = FulfillmentStore.truncate(remark, 512);
        l.createdAt = s.nowLdt();
        logs.insert(l);
    }

    /** 同一工单同一请求号已处理过（重复提交直接返回上次结果）。 */
    boolean replayed(String workOrderNo, String requestId) {
        return requestId != null
                && !requestId.isBlank()
                && logs.selectCount(new QueryWrapper<WorkOrderLogRow>()
                                .eq("work_order_no", workOrderNo)
                                .eq("request_id", requestId))
                        > 0;
    }

    private void publish(DomainEvent e) {
        s.publish(e);
    }

    private static BizException stateError() {
        return new BizException(FulfillmentError.FUL_WORK_ORDER_STATE);
    }

    // ---------------------------------------------------------------- 建单

    /** SERVICE 行的履约单与工单（fulfill 时调用，幂等键 (order_no, 0, SERVICE_APPOINTMENT) 与 uk_item）。 */
    void createFor(FulfillCommand cmd, List<String> providerDeliveryNos, byte[] address) {
        List<FulfillmentLineDto> lines = cmd.lines().stream()
                .filter(l -> "SERVICE".equals(l.itemType()) && l.service() != null)
                .filter(l -> !ServiceType.WARRANTY_EXTENSION
                        .name()
                        .equals(l.service().serviceType()))
                .toList();
        if (lines.isEmpty()) {
            return;
        }
        FulfillmentOrderRow existing = s.orders.selectOne(new QueryWrapper<FulfillmentOrderRow>()
                .eq("order_no", cmd.orderNo())
                .eq("period_no", cmd.periodNo())
                .eq("fulfillment_type", FulfillmentType.SERVICE_APPOINTMENT.name()));
        if (existing != null) {
            return;
        }
        Instant now = s.now();
        FulfillmentOrderRow fo = new FulfillmentOrderRow();
        fo.id = s.ids.nextId();
        fo.fulfillmentNo = "FO" + fo.id;
        fo.orderNo = cmd.orderNo();
        fo.parentOrderNo = cmd.parentOrderNo();
        fo.bizCode = cmd.bizCode();
        fo.sellerId = cmd.sellerId();
        fo.buyerId = cmd.buyerId();
        fo.fulfillmentType = FulfillmentType.SERVICE_APPOINTMENT;
        fo.periodNo = cmd.periodNo();
        fo.deliveryBy = cmd.deliveryBy();
        fo.status = FulfillmentOrderStatus.IN_PROGRESS.name();
        fo.version = 0;
        fo.createdAt = FulfillmentStore.ldt(now);
        fo.updatedAt = fo.createdAt;
        s.orders.insert(fo);
        // 先建上门工单，再建合并上门的工单（combined_with 指向同主行的上门工单）
        Map<Long, String> primaryByParent = new HashMap<>();
        List<FulfillmentLineDto> ordered = new ArrayList<>(lines);
        ordered.sort((a, b) -> Boolean.compare(combined(a), combined(b)));
        for (FulfillmentLineDto l : ordered) {
            FulfillmentItemRow i = new FulfillmentItemRow();
            i.id = s.ids.nextId();
            i.fulfillmentNo = fo.fulfillmentNo;
            i.itemId = l.itemId();
            i.offerId = l.offerId();
            i.productId = l.productId();
            i.itemType = l.itemType();
            i.parentItemId = l.parentItemId();
            i.quantity = l.quantity().value();
            i.title = FulfillmentStore.truncate(l.title(), 255);
            i.payAmount = l.payAmount() == null ? null : l.payAmount().amount();
            i.serviceType = l.service().serviceType();
            items.insert(i);
            ServiceWorkOrderRow r = newRow(cmd, fo.fulfillmentNo, l, address, now);
            ServiceType type = ServiceType.valueOf(l.service().serviceType());
            if (type.deliveredByProvider() && !providerDeliveryNos.isEmpty()) {
                r.deliveryNo = providerDeliveryNos.getFirst();
            }
            if (type.combinedVisit()) {
                r.combinedWith = primaryByParent.get(l.parentItemId());
            } else {
                primaryByParent.putIfAbsent(l.parentItemId(), r.workOrderNo);
            }
            orders.insert(r);
            log(r, null, "CREATE", Actor.SYSTEM, null, null);
            publish(new WorkOrderCreated(
                    DomainEvent.newEventId(),
                    r.workOrderNo,
                    now,
                    r.orderNo,
                    r.itemId,
                    r.parentItemId,
                    r.serviceType,
                    r.status,
                    null,
                    fo.bizCode));
            String holdNo = l.service().slotHoldNo();
            if (holdNo != null && !holdNo.isBlank() && r.combinedWith == null) {
                ServiceCapacitySlotRow slot = slots.bookHold(holdNo, cmd.orderNo());
                if (slot != null) {
                    applySlot(r, slot, holdNo, false, Actor.SYSTEM, null);
                } else {
                    // 占用已失效且时段已满：工单留在待预约，买家重选；开始计提醒与到期
                    resetScheduleClock(r, now);
                    save(r);
                    log(r, r.status, "SCHEDULE", Actor.SYSTEM, null, "Slot no longer available; buyer must rebook");
                }
            }
        }
        for (String no : providerDeliveryNos) {
            linkDelivery(no, cmd.orderNo());
        }
    }

    private static boolean combined(FulfillmentLineDto l) {
        return ServiceType.valueOf(l.service().serviceType()).combinedVisit();
    }

    /** 发货单回填首个送装工单（work_order_no）。 */
    private void linkDelivery(String deliveryNo, String orderNo) {
        ofOrder(orderNo).stream()
                .filter(w -> deliveryNo.equals(w.deliveryNo))
                .findFirst()
                .ifPresent(w -> s.deliveries.update(
                        null,
                        new UpdateWrapper<DeliveryOrderRow>()
                                .set("work_order_no", w.workOrderNo)
                                .eq("delivery_no", deliveryNo)));
    }

    private ServiceWorkOrderRow newRow(
            FulfillCommand cmd, String fulfillmentNo, FulfillmentLineDto l, byte[] address, Instant now) {
        ServiceWorkOrderRow r = new ServiceWorkOrderRow();
        r.id = s.ids.nextId();
        r.workOrderNo = "WO" + r.id;
        r.fulfillmentNo = fulfillmentNo;
        r.orderNo = cmd.orderNo();
        r.itemId = l.itemId();
        r.parentItemId = l.parentItemId() == null ? 0L : l.parentItemId();
        r.sellerId = cmd.sellerId();
        r.buyerId = cmd.buyerId();
        r.serviceOfferId = l.offerId();
        r.serviceProductId = l.productId();
        r.serviceType = l.service().serviceType();
        r.title = FulfillmentStore.truncate(l.title(), 255);
        r.quantity = l.quantity().value();
        Set<String> lic = l.service().requiredLicenses();
        r.requiredLicenses = lic == null || lic.isEmpty() ? null : String.join(",", lic);
        r.addressSnapshot = address;
        r.serviceZip = cmd.shipTo().zip();
        r.serviceState =
                cmd.shipTo().state() == null ? null : cmd.shipTo().state().toUpperCase(Locale.ROOT);
        r.status = WorkOrderStatus.PENDING_SCHEDULE.name();
        r.rescheduleCount = 0;
        r.noShowCount = 0;
        r.reassignCount = 0;
        r.seq = 0;
        r.version = 0;
        r.createdAt = FulfillmentStore.ldt(now);
        r.updatedAt = r.createdAt;
        return r;
    }

    static Set<String> licenses(ServiceWorkOrderRow r) {
        return r.requiredLicenses == null
                ? Set.of()
                : new LinkedHashSet<>(Arrays.asList(r.requiredLicenses.split(",")));
    }

    // ---------------------------------------------------------------- 预约、改约、派单

    /** 把时段写入工单（产能已占）：→ SCHEDULED，发 WorkOrderScheduled，然后尝试自动派单。从属工单同步。 */
    private void applySlot(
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
        applyWindow(r, slot);
        r.status = WorkOrderStatus.SCHEDULED.name();
        r.visitRemindedAt = null;
        r.scheduleDueAt = null;
        r.expireAt = null;
        if (reschedule) {
            r.rescheduleCount = r.rescheduleCount + 1;
        }
        save(r);
        log(
                r,
                from,
                reschedule ? "RESCHEDULE" : "SCHEDULE",
                actor,
                requestId,
                slot.serviceDate + " " + slot.windowCode);
        for (ServiceWorkOrderRow c : companions(r.workOrderNo)) {
            if (status(c).terminal()) {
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
            save(c);
            log(c, cf, "SCHEDULE", actor, null, "Combined with " + r.workOrderNo);
        }
        publish(new WorkOrderScheduled(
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
        tryDispatch(r, Actor.SYSTEM);
    }

    /** 工单的日期与时间窗口跟随时段：各服务方同一窗口代码的起止时间、时区可以不同（换服务方时不能还显示原来的时间，变更 iteration-5 #287）。 */
    private void applyWindow(ServiceWorkOrderRow r, ServiceCapacitySlotRow slot) {
        String tz = slots.timeZone(slot.providerId, r.serviceType);
        ZoneId zone = ZoneId.of(tz);
        r.scheduledDate = slot.serviceDate;
        r.windowCode = slot.windowCode;
        r.windowStart = FulfillmentStore.ldt(
                slot.serviceDate.atTime(slot.windowStart).atZone(zone).toInstant());
        r.windowEnd = FulfillmentStore.ldt(
                slot.serviceDate.atTime(slot.windowEnd).atZone(zone).toInstant());
        r.timeZone = tz;
    }

    /** 买家或运营预约 / 改约；byOps 不受 24 小时限制。 */
    WorkOrderView schedule(ServiceWorkOrderRow r, long slotId, Actor actor, String requestId, boolean byOps) {
        if (replayed(r.workOrderNo, requestId)) {
            return view(r);
        }
        WorkOrderStatus st = status(r);
        boolean reschedule = st == WorkOrderStatus.SCHEDULED || st == WorkOrderStatus.DISPATCHED;
        WorkOrderRules.Facts f = facts(r);
        if (r.combinedWith != null || r.holdBizNo != null || !(reschedule || st == WorkOrderStatus.PENDING_SCHEDULE)) {
            throw stateError();
        }
        if (!byOps) {
            if (reschedule && !WorkOrderRules.reschedulable(f, s.now())) {
                throw new BizException(FulfillmentError.FUL_RESCHEDULE_TOO_LATE);
            }
            if (!reschedule && !WorkOrderRules.bookable(f)) {
                throw stateError();
            }
        }
        requireSlotEligible(r, slotId);
        if (r.slotId != null && r.slotId == slotId && reschedule) {
            return view(r);
        }
        if (slots.slots.book(slotId) == 0) {
            throw new BizException(FulfillmentError.FUL_SLOT_FULL);
        }
        releaseBooked(r);
        applySlot(r, slots.slot(slotId), null, reschedule, actor, requestId);
        return view(r);
    }

    /** 时段须属于本工单可选范围（同一查询判定）。 */
    private void requireSlotEligible(ServiceWorkOrderRow r, long slotId) {
        ServiceCapacitySlotRow slot = slots.slot(slotId);
        boolean ok = slots.candidates(r.serviceZip, r.serviceState, r.serviceType, licenses(r)).stream()
                .anyMatch(c -> c.provider().id.equals(slot.providerId));
        if (!ok) {
            throw new BizException(FulfillmentError.FUL_SERVICE_NOT_COVERED);
        }
        if (slot.serviceDate.isBefore(slots.today())) {
            throw new BizException(FulfillmentError.FUL_SLOT_FULL);
        }
    }

    private void releaseBooked(ServiceWorkOrderRow r) {
        if (r.slotId != null) {
            slots.slots.releaseBooked(r.slotId);
        }
    }

    private void clearSlot(ServiceWorkOrderRow r) {
        r.slotId = null;
        r.holdNo = null;
        r.scheduledDate = null;
        r.windowCode = null;
        r.windowStart = null;
        r.windowEnd = null;
    }

    /** 自动派单：服务方由时段定，资质有效且未被售后暂停才派；否则留在 SCHEDULED 由派单任务重试或转人工待办。 */
    boolean tryDispatch(ServiceWorkOrderRow r, Actor actor) {
        if (status(r) != WorkOrderStatus.SCHEDULED || r.holdBizNo != null || r.providerId == null) {
            return false;
        }
        ServiceProviderRow p = slots.providers.selectById(r.providerId);
        if (p == null
                || !ServiceSlots.ACTIVE.equals(p.status)
                || !slots.licensesValid(p.id, r.serviceState, licenses(r))) {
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
        save(r);
        log(r, from, "DISPATCH", actor, null, remark);
        for (ServiceWorkOrderRow c : companions(r.workOrderNo)) {
            if (status(c) == WorkOrderStatus.SCHEDULED) {
                String cf = c.status;
                c.providerId = providerId;
                c.technicianId = technicianId;
                c.windowStart = r.windowStart;
                c.windowEnd = r.windowEnd;
                c.timeZone = r.timeZone;
                c.status = WorkOrderStatus.DISPATCHED.name();
                save(c);
                log(c, cf, "DISPATCH", actor, null, "Combined with " + r.workOrderNo);
            }
        }
        publish(new WorkOrderDispatched(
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
        WorkOrderStatus st = status(r);
        if ((st != WorkOrderStatus.SCHEDULED && st != WorkOrderStatus.DISPATCHED)
                || r.holdBizNo != null
                || r.combinedWith != null) {
            throw stateError();
        }
        ServiceProviderRow p = slots.providers.selectById(providerId);
        if (p == null) {
            throw new BizException(FulfillmentError.FUL_PROVIDER_NOT_FOUND);
        }
        if (!ServiceSlots.ACTIVE.equals(p.status) || !slots.licensesValid(providerId, r.serviceState, licenses(r))) {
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
            save(r);
            log(r, from, "REASSIGN", actor, null, "Manual");
            syncCompanions(r, actor);
            publish(new WorkOrderDispatched(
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
        return view(r);
    }

    private void moveSlot(ServiceWorkOrderRow r, long providerId) {
        if (r.scheduledDate == null) {
            return;
        }
        ServiceCapacitySlotRow target = slots.slots.selectOne(new QueryWrapper<ServiceCapacitySlotRow>()
                .eq("provider_id", providerId)
                .eq("service_date", r.scheduledDate)
                .eq("window_code", r.windowCode));
        releaseBooked(r);
        if (target != null && slots.slots.book(target.id) == 1) {
            r.slotId = target.id;
            applyWindow(r, target);
        } else {
            r.slotId = null;
        }
    }

    /** 技师须属于该服务方、在职、有该服务技能，所需技师级资质（EPA 608）有效。 */
    void requireTechnician(long providerId, long technicianId, ServiceWorkOrderRow r) {
        ServiceTechnicianRow t = technicians.selectById(technicianId);
        if (t == null || !t.providerId.equals(providerId) || !"ACTIVE".equals(t.status)) {
            throw new BizException(FulfillmentError.FUL_LICENSE_INVALID);
        }
        if (licenses(r).contains("EPA_608")) {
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
        WorkOrderStatus st = status(r);
        if (st != WorkOrderStatus.SCHEDULED && st != WorkOrderStatus.DISPATCHED && st != WorkOrderStatus.IN_PROGRESS) {
            throw stateError();
        }
        String from = r.status;
        Long old = r.providerId;
        ServiceCapacitySlotRow target = null;
        if (r.scheduledDate != null) {
            for (ServiceSlots.Candidate c :
                    slots.candidates(r.serviceZip, r.serviceState, r.serviceType, licenses(r))) {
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
        releaseBooked(r);
        r.technicianId = null;
        r.reassignCount = r.reassignCount + 1;
        r.status = WorkOrderStatus.SCHEDULED.name();
        r.startedAt = null;
        if (target != null) {
            r.providerId = target.providerId;
            r.slotId = target.id;
            applyWindow(r, target);
        } else {
            r.providerId = null;
            r.slotId = null;
        }
        save(r);
        log(r, from, "REASSIGN", actor, null, reason);
        syncCompanions(r, actor);
        publish(new WorkOrderReassigned(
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
        for (ServiceWorkOrderRow c : companions(r.workOrderNo)) {
            if (status(c).terminal()) {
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
            save(c);
            log(c, cf, "REASSIGN", actor, null, "Combined with " + r.workOrderNo);
        }
    }

    // ---------------------------------------------------------------- 执行

    void start(ServiceWorkOrderRow r, Long technicianId, Actor actor, String requestId) {
        if (replayed(r.workOrderNo, requestId) || status(r) == WorkOrderStatus.IN_PROGRESS) {
            return;
        }
        if (status(r) != WorkOrderStatus.DISPATCHED || r.holdBizNo != null) {
            throw stateError();
        }
        Instant now = s.now();
        String from = r.status;
        r.status = WorkOrderStatus.IN_PROGRESS.name();
        r.startedAt = FulfillmentStore.ldt(now);
        if (technicianId != null) {
            r.technicianId = technicianId;
        }
        save(r);
        log(r, from, "START", actor, requestId, null);
        for (ServiceWorkOrderRow c : companions(r.workOrderNo)) {
            if (status(c) == WorkOrderStatus.DISPATCHED) {
                start(c, technicianId, actor, null);
            }
        }
        publish(new WorkOrderStarted(
                DomainEvent.newEventId(),
                r.workOrderNo,
                now,
                r.orderNo,
                r.itemId,
                r.serviceType,
                now,
                s.bizCodeOf(r.orderNo)));
    }

    void addProof(ServiceWorkOrderRow r, ProofCommand cmd, Actor actor) {
        if (cmd.fileKey() != null) {
            files.requireIssued(r.workOrderNo, cmd.fileKey());
        }
        WorkOrderProofRow p = new WorkOrderProofRow();
        p.id = s.ids.nextId();
        p.workOrderNo = r.workOrderNo;
        p.proofType = cmd.proofType();
        p.fileKey = cmd.fileKey();
        p.content = FulfillmentStore.truncate(cmd.content(), 256);
        p.geoLat = cmd.at() == null ? null : cmd.at().lat();
        p.geoLng = cmd.at() == null ? null : cmd.at().lng();
        p.operatorType = actor.type();
        p.operatorId = actor.id();
        p.createdAt = s.nowLdt();
        proofs.insert(p);
    }

    List<WorkOrderProofRow> proofsOf(String workOrderNo) {
        return proofs.selectList(new QueryWrapper<WorkOrderProofRow>()
                .eq("work_order_no", workOrderNo)
                .orderByAsc("id"));
    }

    /** IN_PROGRESS → COMPLETED。送装一体：未登记提货的先补提货，完工视为发货单签收。 */
    void complete(ServiceWorkOrderRow r, Actor actor, String requestId, boolean checkProofs) {
        if (replayed(r.workOrderNo, requestId) || status(r) == WorkOrderStatus.COMPLETED) {
            return;
        }
        if (status(r) != WorkOrderStatus.IN_PROGRESS) {
            throw stateError();
        }
        if (checkProofs
                && !WorkOrderRules.proofComplete(
                        proofsOf(r.workOrderNo).stream().map(p -> p.proofType).toList())) {
            throw new BizException(FulfillmentError.FUL_PROOF_REQUIRED);
        }
        Instant now = s.now();
        String from = r.status;
        r.status = WorkOrderStatus.COMPLETED.name();
        r.completedAt = FulfillmentStore.ldt(now);
        save(r);
        log(r, from, "COMPLETE", actor, requestId, null);
        publish(new WorkOrderCompleted(
                DomainEvent.newEventId(),
                r.workOrderNo,
                now,
                r.orderNo,
                r.buyerId,
                r.itemId,
                r.parentItemId,
                r.serviceType,
                now,
                r.redoOf,
                s.bizCodeOf(r.orderNo)));
        for (ServiceWorkOrderRow c : companions(r.workOrderNo)) {
            if (status(c) == WorkOrderStatus.IN_PROGRESS) {
                complete(c, actor, null, false);
            }
        }
        afterVisitEnded(r, now);
        closeServiceFulfillment(r);
    }

    /** 买家爽约：第一次回到待预约（释放时段），第二次 FAILED。 */
    void noShow(ServiceWorkOrderRow r, Actor actor, String requestId) {
        if (replayed(r.workOrderNo, requestId)) {
            return;
        }
        WorkOrderStatus st = status(r);
        if (st != WorkOrderStatus.SCHEDULED && st != WorkOrderStatus.DISPATCHED && st != WorkOrderStatus.IN_PROGRESS) {
            throw stateError();
        }
        int count = r.noShowCount + 1;
        if (WorkOrderRules.afterNoShow(count) == WorkOrderStatus.FAILED) {
            r.noShowCount = count;
            fail(r, "BUYER_NO_SHOW", actor, requestId, "Second buyer no-show");
            return;
        }
        String from = r.status;
        r.noShowCount = count;
        releaseBooked(r);
        clearSlot(r);
        r.status = WorkOrderStatus.PENDING_SCHEDULE.name();
        r.technicianId = null;
        r.startedAt = null;
        if (ServiceType.valueOf(r.serviceType).deliveredByProvider() || r.goodsDeliveredAt != null) {
            resetScheduleClock(r, s.now());
        }
        save(r);
        log(r, from, "NO_SHOW", actor, requestId, null);
        for (ServiceWorkOrderRow c : companions(r.workOrderNo)) {
            if (!status(c).terminal()) {
                String cf = c.status;
                clearSlot(c);
                c.status = WorkOrderStatus.PENDING_SCHEDULE.name();
                c.technicianId = null;
                c.startedAt = null;
                save(c);
                log(c, cf, "NO_SHOW", actor, null, "Combined with " + r.workOrderNo);
            }
        }
        publish(new WorkOrderNoShow(
                DomainEvent.newEventId(), r.workOrderNo, s.now(), r.orderNo, r.buyerId, count, s.bizCodeOf(r.orderNo)));
    }

    /** FAILED 终态：释放未到的时段；售后消费 WorkOrderFailed 退服务费。从属工单一并失败。 */
    void fail(ServiceWorkOrderRow r, String reason, Actor actor, String requestId, String remark) {
        if (replayed(r.workOrderNo, requestId) || status(r).terminal()) {
            return;
        }
        Instant now = s.now();
        String from = r.status;
        boolean future =
                r.windowStart != null && FulfillmentStore.instant(r.windowStart).isAfter(now);
        if (future) {
            releaseBooked(r);
        }
        r.status = WorkOrderStatus.FAILED.name();
        r.failReason = reason;
        save(r);
        log(r, from, "FAIL", actor, requestId, remark == null ? reason : reason + ": " + remark);
        publish(new WorkOrderFailed(
                DomainEvent.newEventId(),
                r.workOrderNo,
                now,
                r.orderNo,
                r.buyerId,
                r.itemId,
                r.parentItemId,
                reason,
                r.redoOf,
                feePaid(r),
                s.bizCodeOf(r.orderNo)));
        for (ServiceWorkOrderRow c : companions(r.workOrderNo)) {
            fail(c, reason, actor, null, "Combined with " + r.workOrderNo);
        }
        afterVisitEnded(r, now);
        closeServiceFulfillment(r);
    }

    /** 取消未开工工单并释放时段；已开工或已终结返回 false。 */
    boolean cancel(ServiceWorkOrderRow r, String reason, Actor actor) {
        if (status(r) == WorkOrderStatus.CANCELLED) {
            return true;
        }
        if (!status(r).cancellable()) {
            return false;
        }
        Instant now = s.now();
        String from = r.status;
        releaseBooked(r);
        r.status = WorkOrderStatus.CANCELLED.name();
        r.cancelReason = reason;
        r.holdBizNo = null;
        r.scheduleDueAt = null;
        r.expireAt = null;
        save(r);
        log(r, from, "CANCEL", actor, null, reason);
        publish(new WorkOrderCancelled(
                DomainEvent.newEventId(),
                r.workOrderNo,
                now,
                r.orderNo,
                r.buyerId,
                r.itemId,
                reason,
                r.redoOf,
                feePaid(r),
                s.bizCodeOf(r.orderNo)));
        for (ServiceWorkOrderRow c : companions(r.workOrderNo)) {
            cancel(c, CANCEL_COMBINED, actor);
        }
        afterVisitEnded(r, now);
        closeServiceFulfillment(r);
        return true;
    }

    /** 服务行有实付（INCLUDED 单价 0 时没有钱可退，邮件不说退费；变更 iteration-5 #336）。查不到行时按已付，与旧文案一致。 */
    Boolean feePaid(ServiceWorkOrderRow r) {
        FulfillmentItemRow i = items.selectOne(new QueryWrapper<FulfillmentItemRow>()
                .eq("fulfillment_no", r.fulfillmentNo)
                .eq("item_id", r.itemId)
                .last("LIMIT 1"));
        return i == null || i.payAmount == null || i.payAmount.signum() > 0;
    }

    /**
     * 主商品只退部分件数：工单不取消，上门件数减到还要服务的数量（售后“增值服务”第 2 条；变更 iteration-5 #287）。
     * 按目标值写，只减不增，重放不变。
     */
    void reduceQuantity(ServiceWorkOrderRow r, BigDecimal quantity, String bizNo, Actor actor) {
        if (status(r).terminal() || quantity.signum() <= 0 || quantity.compareTo(r.quantity) >= 0) {
            return;
        }
        r.quantity = quantity;
        save(r);
        log(r, r.status, "REDUCE_QUANTITY", actor, null, bizNo);
    }

    /** 全部工单终结后服务履约单 FULFILLED。 */
    private void closeServiceFulfillment(ServiceWorkOrderRow r) {
        boolean all =
                orders
                        .selectList(new QueryWrapper<ServiceWorkOrderRow>().eq("fulfillment_no", r.fulfillmentNo))
                        .stream()
                        .allMatch(w -> status(w).terminal());
        if (all) {
            s.orders.update(
                    null,
                    new UpdateWrapper<FulfillmentOrderRow>()
                            .set("status", FulfillmentOrderStatus.FULFILLED.name())
                            .set("fulfilled_at", s.nowLdt())
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("fulfillment_no", r.fulfillmentNo)
                            .eq("status", FulfillmentOrderStatus.IN_PROGRESS.name()));
        }
    }

    void hold(ServiceWorkOrderRow r, String bizNo, Actor actor) {
        if (status(r).terminal() || bizNo.equals(r.holdBizNo)) {
            return;
        }
        if (r.holdBizNo != null) {
            throw stateError();
        }
        r.holdBizNo = bizNo;
        save(r);
        log(r, r.status, "HOLD", actor, null, bizNo);
    }

    void releaseHold(ServiceWorkOrderRow r, String bizNo, Actor actor) {
        if (!bizNo.equals(r.holdBizNo)) {
            return;
        }
        r.holdBizNo = null;
        save(r);
        log(r, r.status, "RELEASE_HOLD", actor, null, bizNo);
        tryDispatch(r, Actor.SYSTEM);
    }

    /** 质量返工：原单须已完成；新工单待预约（下一 seq），保留原服务方优先，不再收费。幂等键 bizNo + 原工单。 */
    ServiceWorkOrderRow redo(ServiceWorkOrderRow r, String bizNo, String remark, Actor actor) {
        if (status(r) != WorkOrderStatus.COMPLETED) {
            throw stateError();
        }
        String request = "REDO:" + bizNo;
        List<ServiceWorkOrderRow> same = orders.selectList(new QueryWrapper<ServiceWorkOrderRow>()
                .eq("order_no", r.orderNo)
                .eq("item_id", r.itemId));
        for (ServiceWorkOrderRow x : same) {
            if (r.workOrderNo.equals(x.redoOf) && replayed(x.workOrderNo, request)) {
                return x;
            }
        }
        Instant now = s.now();
        ServiceWorkOrderRow n = new ServiceWorkOrderRow();
        n.id = s.ids.nextId();
        n.workOrderNo = "WO" + n.id;
        n.fulfillmentNo = r.fulfillmentNo;
        n.orderNo = r.orderNo;
        n.itemId = r.itemId;
        n.parentItemId = r.parentItemId;
        n.sellerId = r.sellerId;
        n.buyerId = r.buyerId;
        n.serviceOfferId = r.serviceOfferId;
        n.serviceProductId = r.serviceProductId;
        n.serviceType = r.serviceType;
        n.title = r.title;
        n.quantity = r.quantity;
        n.requiredLicenses = r.requiredLicenses;
        n.addressSnapshot = r.addressSnapshot;
        n.serviceZip = r.serviceZip;
        n.serviceState = r.serviceState;
        n.status = WorkOrderStatus.PENDING_SCHEDULE.name();
        n.rescheduleCount = 0;
        n.noShowCount = 0;
        n.reassignCount = 0;
        n.redoOf = r.workOrderNo;
        n.seq = same.stream().mapToInt(x -> x.seq).max().orElse(0) + 1;
        n.goodsDeliveredAt = FulfillmentStore.ldt(now);
        resetScheduleClock(n, now);
        n.version = 0;
        n.createdAt = FulfillmentStore.ldt(now);
        n.updatedAt = n.createdAt;
        orders.insert(n);
        log(n, null, "REDO", actor, request, remark);
        s.orders.update(
                null,
                new UpdateWrapper<FulfillmentOrderRow>()
                        .set("status", FulfillmentOrderStatus.IN_PROGRESS.name())
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("fulfillment_no", r.fulfillmentNo)
                        // 只把已完结的服务履约单重新打开（已是 IN_PROGRESS 不用改；变更 iteration-5 #852）
                        .eq("status", FulfillmentOrderStatus.FULFILLED.name()));
        publish(new WorkOrderCreated(
                DomainEvent.newEventId(),
                n.workOrderNo,
                now,
                n.orderNo,
                n.itemId,
                n.parentItemId,
                n.serviceType,
                n.status,
                r.workOrderNo,
                s.bizCodeOf(n.orderNo)));
        return n;
    }

    // ---------------------------------------------------------------- 主商品签收与送装发货单

    private void resetScheduleClock(ServiceWorkOrderRow r, Instant from) {
        r.scheduleDueAt = FulfillmentStore.ldt(from.plus(remindAfter()));
        r.expireAt = FulfillmentStore.ldt(from.plus(expireAfter()));
    }

    Duration remindAfter() {
        return config.getDuration("fulfillment.service.schedule-remind-after", Duration.ofDays(14));
    }

    Duration expireAfter() {
        return config.getDuration("fulfillment.service.schedule-expire-after", Duration.ofDays(60));
    }

    /** 主商品全部签收（OrderDelivered 同事务）：签收后预约的工单开放预约、开始计提醒与 60 天期限。 */
    List<ServiceWorkOrderRow> onGoodsDelivered(String orderNo, Instant at) {
        List<ServiceWorkOrderRow> opened = new ArrayList<>();
        for (ServiceWorkOrderRow r : ofOrder(orderNo)) {
            if (r.goodsDeliveredAt != null || status(r).terminal()) {
                continue;
            }
            r.goodsDeliveredAt = FulfillmentStore.ldt(at);
            if (status(r) == WorkOrderStatus.PENDING_SCHEDULE && r.combinedWith == null) {
                resetScheduleClock(r, at);
                opened.add(r);
            }
            save(r);
        }
        return opened;
    }

    /**
     * 工单终结后的送装发货单：全部送装工单终结时——已提货的视为签收（完工或安装失败，商品都留给买家，专题“增值服务”）；
     * 未提货的改走快递（设计未覆盖：工单取消或失败而主商品未退款时，商品仍要送到买家，主流电商改由常规配送，变更 iteration-5 #124）。
     */
    private void afterVisitEnded(ServiceWorkOrderRow r, Instant at) {
        if (r.deliveryNo == null) {
            return;
        }
        boolean allEnded =
                orders.selectList(new QueryWrapper<ServiceWorkOrderRow>().eq("delivery_no", r.deliveryNo)).stream()
                        .allMatch(w -> status(w).terminal());
        if (!allEnded) {
            return;
        }
        DeliveryOrderRow d = s.deliveryForUpdate(r.deliveryNo);
        if (DeliveryStatus.SHIPPED.name().equals(d.status)) {
            markProviderDelivered(d, at);
        } else if (DeliveryStatus.PENDING_PROVIDER_PICKUP.name().equals(d.status)) {
            s.deliveries.update(
                    null,
                    new UpdateWrapper<DeliveryOrderRow>()
                            .set("ship_mode", "CARRIER")
                            .set("status", DeliveryStatus.PENDING_LABEL.name())
                            .set("auto_label_at", FulfillmentStore.ldt(at))
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("delivery_no", d.deliveryNo)
                            .eq("status", DeliveryStatus.PENDING_PROVIDER_PICKUP.name()));
            log.info("provider delivery converted to carrier: delivery={}", d.deliveryNo);
        }
    }

    private void markProviderDelivered(DeliveryOrderRow d, Instant at) {
        for (PackageRow p : s.packagesOf(d.deliveryNo)) {
            if (!PackageStatus.OUTBOUND.name().equals(p.status)
                    || TrackStatus.DELIVERED.name().equals(p.trackStatus)) {
                continue;
            }
            int n = s.packages.update(
                    null,
                    new UpdateWrapper<PackageRow>()
                            .set("track_status", TrackStatus.DELIVERED.name())
                            .set("delivered_at", FulfillmentStore.ldt(at))
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("package_no", p.packageNo)
                            // 并发的轨迹回写已签收时不再重复发 PackageDelivered（变更 iteration-5 #852）
                            .eq("status", PackageStatus.OUTBOUND.name())
                            .and(w -> w.isNull("track_status").or().ne("track_status", TrackStatus.DELIVERED.name())));
            if (n == 0) {
                continue;
            }
            s.publish(new PackageDelivered(
                    DomainEvent.newEventId(),
                    p.packageNo,
                    at,
                    d.orderNo,
                    d.buyerId,
                    d.deliveryNo,
                    p.packageNo,
                    s.packageItems(p.packageNo).stream().map(i -> i.itemId).toList(),
                    at,
                    d.bizCode));
        }
        progress.deliveryDeliveredCheck(d.deliveryNo, at);
    }

    /** 服务方到仓提货：建无运单包裹并按扫码出库走（同步调库存 ship、发 PackageShipped、OrderShipped）。幂等。 */
    void providerPickup(String deliveryNo, long providerId) {
        DeliveryOrderRow d = s.deliveryForUpdate(deliveryNo);
        if (DeliveryStatus.SHIPPED.name().equals(d.status)
                || DeliveryStatus.DELIVERED.name().equals(d.status)) {
            return;
        }
        if (!DeliveryStatus.PENDING_PROVIDER_PICKUP.name().equals(d.status)
                || d.aftersaleHold != null
                || Boolean.TRUE.equals(d.riskHold)
                || d.disputeHold != null) {
            throw new BizException(FulfillmentError.FUL_STATE_INVALID);
        }
        boolean ours = orders.selectList(new QueryWrapper<ServiceWorkOrderRow>().eq("delivery_no", deliveryNo)).stream()
                .anyMatch(w -> Long.valueOf(providerId).equals(w.providerId));
        if (!ours) {
            throw new BizException(FulfillmentError.FUL_STATE_INVALID);
        }
        Instant now = s.now();
        PackageRow p = new PackageRow();
        p.id = s.ids.nextId();
        p.packageNo = "PK" + p.id;
        p.direction = Direction.OUTBOUND.name();
        p.bizNo = d.deliveryNo;
        p.orderNo = d.orderNo;
        p.bizCode = s.bizCodeOfDelivery(d);
        p.seq = 1;
        p.sellerId = d.sellerId;
        p.warehouseId = d.warehouseId;
        p.trackingEditCount = 0;
        p.costAdjustment = BigDecimal.ZERO;
        p.signatureRequired = false;
        p.chargeBuyer = false;
        p.claimStatus = ClaimStatus.NONE.name();
        p.currency = SiteContext.currencyCode();
        p.status = PackageStatus.LABELED.name();
        p.voidStatus = PackageVoidStatus.NONE.name();
        p.voidAttempts = 0;
        p.trackStatus = TrackStatus.PRE_TRANSIT.name();
        p.signatureObtained = false;
        p.deliveryPhoto = false;
        p.staleAlerted = true;
        p.destZip = d.receiverZip;
        p.idempotencyKey = d.deliveryNo + "#provider";
        p.version = 0;
        p.createdAt = FulfillmentStore.ldt(now);
        p.updatedAt = p.createdAt;
        s.packages.insert(p);
        for (DeliveryItemRow i : s.items(d.deliveryNo)) {
            PackageItemRow pi = new PackageItemRow();
            pi.id = s.ids.nextId();
            pi.packageNo = p.packageNo;
            pi.itemId = i.itemId;
            pi.quantity = i.quantity;
            s.packageItems.insert(pi);
        }
        s.deliveries.update(
                null,
                new UpdateWrapper<DeliveryOrderRow>()
                        .set("service_provider_id", providerId)
                        .set("updated_at", s.nowLdt())
                        .eq("delivery_no", deliveryNo));
        progress.shipPackage(p.packageNo, now);
    }

    /** 服务地址变更：更新未终结工单；邮编变化且已约时段的释放时段回到待预约。 */
    void updateAddress(String orderNo, PostalAddressDto to, String email) {
        byte[] enc = s.encrypt(to, email);
        for (ServiceWorkOrderRow r : ofOrder(orderNo)) {
            WorkOrderStatus st = status(r);
            if (st.terminal()) {
                continue;
            }
            if (st == WorkOrderStatus.IN_PROGRESS) {
                throw stateError();
            }
            boolean zipChanged = !to.zip().equals(r.serviceZip);
            String from = r.status;
            r.addressSnapshot = enc;
            r.serviceZip = to.zip();
            r.serviceState = to.state() == null ? null : to.state().toUpperCase(Locale.ROOT);
            if (zipChanged && st != WorkOrderStatus.PENDING_SCHEDULE) {
                if (r.combinedWith == null) {
                    releaseBooked(r);
                }
                clearSlot(r);
                r.providerId = null;
                r.technicianId = null;
                r.status = WorkOrderStatus.PENDING_SCHEDULE.name();
                if (r.combinedWith == null
                        && (ServiceType.valueOf(r.serviceType).deliveredByProvider() || r.goodsDeliveredAt != null)) {
                    resetScheduleClock(r, s.now());
                }
            }
            save(r);
            log(r, from, "ADDRESS_CHANGED", Actor.SYSTEM, null, zipChanged ? "Zip changed, rebook required" : null);
            if (zipChanged && st != WorkOrderStatus.PENDING_SCHEDULE && r.combinedWith == null) {
                publish(new WorkOrderReassigned(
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

    List<SlotView> slotsFor(ServiceWorkOrderRow r, java.time.LocalDate from, int days) {
        return slots.list(new com.yuanyuan.fulfillment.api.ServiceAppointmentApi.ListSlotsQuery(
                r.serviceZip, r.serviceState, r.serviceType, licenses(r), from, days));
    }
}
