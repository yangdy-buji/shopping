package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 交易与售后用的上门服务接口：时段占用、覆盖判定、按订单的工单操作（迭代 6 切片 6A）。 */
@Service
class ServiceAppointmentService implements ServiceAppointmentApi {

    private final WorkOrderStore workOrders;
    private final WorkOrderViews workOrderViews;
    private final WorkOrderScheduling scheduling;
    private final WorkOrderExecution execution;
    private final WorkOrderDelivery providerDelivery;
    private final ServiceSlots slots;

    ServiceAppointmentService(
            WorkOrderStore workOrders,
            WorkOrderViews workOrderViews,
            WorkOrderScheduling scheduling,
            WorkOrderExecution execution,
            WorkOrderDelivery providerDelivery,
            ServiceSlots slots) {
        this.workOrders = workOrders;
        this.workOrderViews = workOrderViews;
        this.scheduling = scheduling;
        this.execution = execution;
        this.providerDelivery = providerDelivery;
        this.slots = slots;
    }

    @Override
    public List<SlotView> listSlots(ListSlotsQuery query) {
        return slots.list(query);
    }

    @Override
    @Transactional
    public SlotHoldView holdSlot(HoldSlotCommand cmd) {
        return slots.hold(cmd);
    }

    @Override
    @Transactional
    public void releaseSlot(String holdNo) {
        slots.releaseByNo(holdNo);
    }

    @Override
    @Transactional
    public void releaseByOrder(String parentOrderNo) {
        slots.releaseByOrder(parentOrderNo);
    }

    @Override
    public SlotHoldStatusView getHoldByOrder(String parentOrderNo) {
        return slots.statusByOrder(parentOrderNo);
    }

    @Override
    public CoverageView checkCoverage(CoverageQuery query) {
        return slots.coverage(query);
    }

    @Override
    @Transactional
    public List<WorkOrderView> cancelWorkOrders(CancelWorkOrdersCommand cmd) {
        // 取消主工单会连带取消合并上门的从属工单（同一主行）：逐个重读，避免拿旧行再写撞版本冲突（变更 iteration-5 #849）
        List<WorkOrderView> out = new ArrayList<>();
        for (ServiceWorkOrderRow listed : workOrders.ofOrder(cmd.orderNo())) {
            if (listed.parentItemId != cmd.parentItemId()) {
                continue;
            }
            ServiceWorkOrderRow r = workOrders.require(listed.workOrderNo);
            if (execution.cancel(r, cmd.reason(), WorkOrderStore.Actor.SYSTEM)) {
                out.add(workOrderViews.view(r));
            }
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<WorkOrderView> listByOrder(String orderNo) {
        return workOrders.ofOrder(orderNo).stream().map(workOrderViews::view).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public WorkOrderView getWorkOrder(String workOrderNo) {
        ServiceWorkOrderRow r =
                workOrders.orders.selectOne(new QueryWrapper<ServiceWorkOrderRow>().eq("work_order_no", workOrderNo));
        return r == null ? null : workOrderViews.view(r);
    }

    @Override
    @Transactional
    public WorkOrderView holdWorkOrder(WorkOrderHoldCommand cmd) {
        ServiceWorkOrderRow r = workOrders.require(cmd.workOrderNo());
        execution.hold(r, cmd.bizNo(), WorkOrderStore.Actor.SYSTEM);
        return workOrderViews.view(r);
    }

    @Override
    @Transactional
    public WorkOrderView releaseWorkOrderHold(WorkOrderHoldCommand cmd) {
        ServiceWorkOrderRow r = workOrders.require(cmd.workOrderNo());
        execution.releaseHold(r, cmd.bizNo(), WorkOrderStore.Actor.SYSTEM);
        return workOrderViews.view(r);
    }

    @Override
    @Transactional
    public CancelWorkOrderResult cancelWorkOrder(CancelWorkOrderCommand cmd) {
        ServiceWorkOrderRow r = workOrders.require(cmd.workOrderNo());
        boolean ok = execution.cancel(r, cmd.reason(), WorkOrderStore.Actor.SYSTEM);
        return new CancelWorkOrderResult(ok, workOrderViews.view(r));
    }

    @Override
    @Transactional
    public WorkOrderView reduceWorkOrderQuantity(ReduceWorkOrderQuantityCommand cmd) {
        ServiceWorkOrderRow r = workOrders.require(cmd.workOrderNo());
        execution.reduceQuantity(r, cmd.quantity().value(), cmd.bizNo(), WorkOrderStore.Actor.SYSTEM);
        return workOrderViews.view(r);
    }

    @Override
    @Transactional
    public WorkOrderView createRedoWorkOrder(RedoWorkOrderCommand cmd) {
        return workOrderViews.view(execution.redo(
                workOrders.require(cmd.workOrderNo()), cmd.bizNo(), cmd.remark(), WorkOrderStore.Actor.SYSTEM));
    }

    @Override
    @Transactional
    public void confirmProviderPickup(String deliveryNo, long providerId) {
        providerDelivery.providerPickup(deliveryNo, providerId);
    }

    @Override
    @Transactional
    public void updateServiceAddress(UpdateServiceAddressCommand cmd) {
        scheduling.updateAddress(cmd.orderNo(), cmd.shipTo(), cmd.buyerEmail());
    }
}
