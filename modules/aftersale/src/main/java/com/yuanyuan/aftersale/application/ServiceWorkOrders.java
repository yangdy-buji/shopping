package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.InterceptFlow.InterceptOutcome;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.CancelWorkOrderCommand;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.CancelWorkOrderResult;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderHoldCommand;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.pricing.core.ItemType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 售后对服务工单的同步调用（售后“增值服务”；迭代 6 切片 6A）：取服务行当前工单、主商品售后期间暂停工单、服务行“拦截”即取消工单。
 * 履约不反查售后，状态都由这里同步告知。先取消工单再退钱（先锁货再退钱的服务版）。
 */
@Component
class ServiceWorkOrders {

    /** 服务行已结束且没有完工：无需再取消，可以直接退。 */
    private static final Set<String> ENDED_UNDONE =
            Set.of(WorkOrderStatus.CANCELLED.name(), WorkOrderStatus.FAILED.name());

    private final ServiceAppointmentApi appointments;

    ServiceWorkOrders(ServiceAppointmentApi appointments) {
        this.appointments = appointments;
    }

    List<WorkOrderView> ofOrder(String orderNo) {
        return appointments.listByOrder(orderNo);
    }

    /** 服务行的当前工单：seq 最大（返工单优先）；按创建顺序取最后一张。 */
    WorkOrderView latest(String orderNo, long itemId) {
        return ofOrder(orderNo).stream()
                .filter(w -> w.itemId() == itemId)
                .max(Comparator.comparing(WorkOrderView::workOrderNo))
                .orElse(null);
    }

    static boolean allService(Agg a) {
        return !a.items.isEmpty()
                && a.items.stream().allMatch(i -> ItemType.SERVICE.name().equals(i.itemType));
    }

    /** 主商品售后建单：暂停其未终结的服务工单，避免师傅空跑。 */
    void holdChildren(Agg a) {
        if (allService(a)) {
            return;
        }
        List<Long> parents = a.items.stream()
                .filter(i -> ItemType.GOODS.name().equals(i.itemType))
                .map(i -> i.itemId)
                .toList();
        for (WorkOrderView w : ofOrder(a.o.orderNo)) {
            if (parents.contains(w.parentItemId())
                    && !WorkOrderStatus.valueOf(w.status()).terminal()) {
                appointments.holdWorkOrder(new WorkOrderHoldCommand(a.no(), w.workOrderNo(), a.o.reasonCode));
            }
        }
    }

    /** 售后终态：解除本单的工单暂停（只有同一售后单能解除，已取消的工单为空操作）。 */
    void releaseChildren(Agg a) {
        if (allService(a)) {
            return;
        }
        for (WorkOrderView w : ofOrder(a.o.orderNo)) {
            if (w.onHold()) {
                appointments.releaseWorkOrderHold(new WorkOrderHoldCommand(a.no(), w.workOrderNo(), null));
            }
        }
    }

    /**
     * 服务行“拦截”：取消工单。已开工或已完工取消失败；已取消或已失败（系统联动单）直接视为成功；只退部分数量的不取消工单（其余数量仍要服务）。
     *
     * @param remaining 各行退前的可退数量，由调用方查好
     */
    List<InterceptOutcome> cancelAll(Agg a, java.util.function.Function<Long, Quantity> remaining) {
        List<InterceptOutcome> out = new ArrayList<>();
        String reason = a.o.linkedAftersaleNo != null ? "MAIN_ITEM_REFUNDED" : "AFTERSALE_REFUND";
        for (ItemRow it : a.items) {
            Quantity q = new Quantity(it.quantity);
            WorkOrderView w = latest(a.o.orderNo, it.itemId);
            boolean ok;
            if (w == null || ENDED_UNDONE.contains(w.status())) {
                ok = true;
            } else if (q.compareTo(remaining.apply(it.itemId)) < 0) {
                ok = WorkOrderStatus.valueOf(w.status()).cancellable();
                if (ok) {
                    appointments.reduceWorkOrderQuantity(new ServiceAppointmentApi.ReduceWorkOrderQuantityCommand(
                            a.no(),
                            w.workOrderNo(),
                            new Quantity(remaining.apply(it.itemId).value().subtract(q.value()))));
                }
            } else {
                CancelWorkOrderResult r =
                        appointments.cancelWorkOrder(new CancelWorkOrderCommand(a.no(), w.workOrderNo(), reason));
                ok = r.cancelled();
            }
            out.add(new InterceptOutcome(it.itemId, ok ? q : Quantity.ZERO, ok, ok ? null : "SERVICE_STARTED"));
        }
        return out;
    }

    /** 没有可退金额（INCLUDED，单价 0）的服务行：不建售后单，直接取消工单。 */
    void cancelDirect(String bizNo, WorkOrderView w, String reason) {
        appointments.cancelWorkOrder(new CancelWorkOrderCommand(bizNo, w.workOrderNo(), reason));
    }

    String redo(String aftersaleNo, String workOrderNo, String remark) {
        return appointments
                .createRedoWorkOrder(new ServiceAppointmentApi.RedoWorkOrderCommand(aftersaleNo, workOrderNo, remark))
                .workOrderNo();
    }
}
