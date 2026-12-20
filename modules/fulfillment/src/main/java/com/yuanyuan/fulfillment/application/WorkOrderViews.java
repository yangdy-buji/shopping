package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.SlotView;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView;
import com.yuanyuan.fulfillment.domain.WorkOrderRules;
import com.yuanyuan.fulfillment.infrastructure.ServiceProviderRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceTechnicianRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderProofRow;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 服务工单（履约“上门服务履约”）：工单的展示：视图、完工凭证与可选时段。
 *
 * <p>写操作按 version 条件更新，影响 0 行即并发冲突（FUL_WORK_ORDER_STATE）；事务由调用方（{@link ServiceAppointmentService} 等）提供。
 */
@Component
class WorkOrderViews {

    /** IN 列表一次最多带这么多工单号。 */
    private static final int PROOF_IN_CHUNK = 500;

    private final WorkOrderStore store;
    private final ServiceSlots slots;
    private final FulfillmentStore s;

    WorkOrderViews(WorkOrderStore store, ServiceSlots slots, FulfillmentStore s) {
        this.store = store;
        this.slots = slots;
        this.s = s;
    }

    WorkOrderView view(ServiceWorkOrderRow r) {
        ServiceProviderRow p = r.providerId == null ? null : slots.providers.selectById(r.providerId);
        ServiceTechnicianRow t = r.technicianId == null ? null : store.technicians.selectById(r.technicianId);
        ZoneId zone = r.timeZone == null ? null : ZoneId.of(r.timeZone);
        WorkOrderRules.Facts f = WorkOrderStore.facts(r);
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

    List<WorkOrderProofRow> proofsOf(String workOrderNo) {
        return store.proofs.selectList(new QueryWrapper<WorkOrderProofRow>()
                .eq("work_order_no", workOrderNo)
                .orderByAsc("id"));
    }

    /**
     * 多个工单的凭证，一次查出按工单号分组（组内按 id 升序，与 {@link #proofsOf(String)} 同序）；没有凭证的工单不在结果里，工单号为空不查库。
     */
    Map<String, List<WorkOrderProofRow>> proofsOf(Collection<String> workOrderNos) {
        Map<String, List<WorkOrderProofRow>> out = new HashMap<>();
        List<String> nos = workOrderNos.stream().distinct().toList();
        for (int from = 0; from < nos.size(); from += PROOF_IN_CHUNK) {
            List<String> chunk = nos.subList(from, Math.min(nos.size(), from + PROOF_IN_CHUNK));
            for (WorkOrderProofRow p : store.proofs.selectList(new QueryWrapper<WorkOrderProofRow>()
                    .in("work_order_no", chunk)
                    .orderByAsc("id"))) {
                out.computeIfAbsent(p.workOrderNo, k -> new ArrayList<>()).add(p);
            }
        }
        return out;
    }

    List<SlotView> slotsFor(ServiceWorkOrderRow r, java.time.LocalDate from, int days) {
        return slots.list(new com.yuanyuan.fulfillment.api.ServiceAppointmentApi.ListSlotsQuery(
                r.serviceZip, r.serviceState, r.serviceType, WorkOrderStore.licenses(r), from, days));
    }
}
