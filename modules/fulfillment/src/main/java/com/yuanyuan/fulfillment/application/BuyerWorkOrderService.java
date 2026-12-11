package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.SlotView;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.BuyerServiceApi;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofExportView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ScheduleCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderDetailView;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 买家端上门服务接口：工单详情、可选时段、预约与改约、凭证导出；只能操作本人的工单。 */
@Service
class BuyerWorkOrderService implements BuyerServiceApi {

    private final WorkOrderStore workOrders;
    private final WorkOrderViews workOrderViews;
    private final WorkOrderScheduling scheduling;
    private final WorkOrderFieldSupport support;
    private final ServiceProofFiles files;

    BuyerWorkOrderService(
            WorkOrderStore workOrders,
            WorkOrderViews workOrderViews,
            WorkOrderScheduling scheduling,
            WorkOrderFieldSupport support,
            ServiceProofFiles files) {
        this.workOrders = workOrders;
        this.workOrderViews = workOrderViews;
        this.scheduling = scheduling;
        this.support = support;
        this.files = files;
    }

    private ServiceWorkOrderRow owned(long buyerId, String no) {
        ServiceWorkOrderRow r = workOrders.require(no);
        if (r.buyerId != buyerId) {
            throw new BizException(FulfillmentError.FUL_WORK_ORDER_NOT_FOUND);
        }
        return r;
    }

    @Override
    @Transactional(readOnly = true)
    public WorkOrderDetailView get(long buyerId, String workOrderNo) {
        return support.detail(owned(buyerId, workOrderNo), true);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SlotView> slots(long buyerId, String workOrderNo, LocalDate from, int days) {
        return workOrderViews.slotsFor(owned(buyerId, workOrderNo), from, days);
    }

    @Override
    @Transactional
    public WorkOrderView schedule(long buyerId, String workOrderNo, ScheduleCommand cmd) {
        return scheduling.schedule(
                owned(buyerId, workOrderNo),
                cmd.slotId(),
                WorkOrderStore.Actor.buyer(buyerId),
                cmd.idempotencyKey(),
                false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProofExportView> exportProofs(long buyerId) {
        List<ProofExportView> out = new ArrayList<>();
        for (ServiceWorkOrderRow r :
                workOrders.orders.selectList(new QueryWrapper<ServiceWorkOrderRow>().eq("buyer_id", buyerId))) {
            for (var p : workOrderViews.proofsOf(r.workOrderNo)) {
                if (!"SERIAL_NO".equals(p.proofType)) {
                    out.add(new ProofExportView(
                            r.workOrderNo,
                            r.orderNo,
                            p.proofType,
                            files.url(p.fileKey),
                            FulfillmentStore.instant(p.createdAt)));
                }
            }
        }
        return out;
    }
}
