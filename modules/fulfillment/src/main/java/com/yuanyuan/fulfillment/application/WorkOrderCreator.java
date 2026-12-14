package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.events.fulfillment.WorkOrderCreated;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.FulfillmentLineDto;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.fulfillment.application.WorkOrderStore.Actor;
import com.yuanyuan.fulfillment.domain.FulfillmentOrderStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentItemMapper;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentItemRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceCapacitySlotRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 服务工单（履约“上门服务履约”）：建单：服务行的履约单与工单（支付成功 fulfill 时调用）。
 *
 * <p>写操作按 version 条件更新，影响 0 行即并发冲突（FUL_WORK_ORDER_STATE）；事务由调用方（{@link ServiceAppointmentService} 等）提供。
 */
@Component
class WorkOrderCreator {

    private final WorkOrderStore store;
    private final WorkOrderScheduling scheduling;
    private final FulfillmentItemMapper items;
    private final ServiceSlots slots;
    private final FulfillmentStore s;

    WorkOrderCreator(
            WorkOrderStore store,
            WorkOrderScheduling scheduling,
            FulfillmentItemMapper items,
            ServiceSlots slots,
            FulfillmentStore s) {
        this.store = store;
        this.scheduling = scheduling;
        this.items = items;
        this.slots = slots;
        this.s = s;
    }

    /** SERVICE 行的履约单与工单（fulfill 时调用，幂等键 (order_no, 0, SERVICE_APPOINTMENT) 与 uk_item）。 */
    void createFor(FulfillCommand cmd, List<String> providerDeliveryNos, byte[] address) {
        List<FulfillmentLineDto> lines = serviceLines(cmd);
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
        FulfillmentOrderRow fo = insertOrder(cmd, now);
        // 先建上门工单，再建合并上门的工单（combined_with 指向同主行的上门工单）
        Map<Long, String> primaryByParent = new HashMap<>();
        List<FulfillmentLineDto> ordered = new ArrayList<>(lines);
        ordered.sort((a, b) -> Boolean.compare(combined(a), combined(b)));
        for (FulfillmentLineDto l : ordered) {
            insertItem(fo, l);
            ServiceWorkOrderRow r = insertWorkOrder(cmd, fo, l, providerDeliveryNos, address, now, primaryByParent);
            bookSlot(cmd, l, r, now);
        }
        for (String no : providerDeliveryNos) {
            linkDelivery(no, cmd.orderNo());
        }
    }

    /** 取要建工单的服务行：SERVICE 行且带服务信息，延保除外。 */
    private static List<FulfillmentLineDto> serviceLines(FulfillCommand cmd) {
        return cmd.lines().stream()
                .filter(l -> "SERVICE".equals(l.itemType()) && l.service() != null)
                .filter(l -> !ServiceType.WARRANTY_EXTENSION
                        .name()
                        .equals(l.service().serviceType()))
                .toList();
    }

    /** 建上门服务履约单（IN_PROGRESS）并落库。 */
    private FulfillmentOrderRow insertOrder(FulfillCommand cmd, Instant now) {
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
        return fo;
    }

    /** 写履约单的服务行明细。 */
    private void insertItem(FulfillmentOrderRow fo, FulfillmentLineDto l) {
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
    }

    /** 建工单：送装类关联首个发货单，合并上门的指向同主行的上门工单；落库、记日志、发 WorkOrderCreated。 */
    private ServiceWorkOrderRow insertWorkOrder(
            FulfillCommand cmd,
            FulfillmentOrderRow fo,
            FulfillmentLineDto l,
            List<String> providerDeliveryNos,
            byte[] address,
            Instant now,
            Map<Long, String> primaryByParent) {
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
        store.orders.insert(r);
        store.log(r, null, "CREATE", Actor.SYSTEM, null, null);
        s.publish(new WorkOrderCreated(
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
        return r;
    }

    /** 下单时带了时段占用且不是合并上门的工单：确认占用并排期；占用失效且时段已满则留在待预约并开始计时。 */
    private void bookSlot(FulfillCommand cmd, FulfillmentLineDto l, ServiceWorkOrderRow r, Instant now) {
        String holdNo = l.service().slotHoldNo();
        if (holdNo != null && !holdNo.isBlank() && r.combinedWith == null) {
            ServiceCapacitySlotRow slot = slots.bookHold(holdNo, cmd.orderNo());
            if (slot != null) {
                scheduling.applySlot(r, slot, holdNo, false, Actor.SYSTEM, null);
            } else {
                // 占用已失效且时段已满：工单留在待预约，买家重选；开始计提醒与到期
                store.resetScheduleClock(r, now);
                store.save(r);
                store.log(r, r.status, "SCHEDULE", Actor.SYSTEM, null, "Slot no longer available; buyer must rebook");
            }
        }
    }

    private static boolean combined(FulfillmentLineDto l) {
        return ServiceType.valueOf(l.service().serviceType()).combinedVisit();
    }

    /** 发货单回填首个送装工单（work_order_no）。 */
    private void linkDelivery(String deliveryNo, String orderNo) {
        store.ofOrder(orderNo).stream()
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
}
