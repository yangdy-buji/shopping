package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.CompleteCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ExceptionCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.GeoPoint;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.TechnicianApi;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderDetailView;
import com.yuanyuan.fulfillment.infrastructure.ServiceTechnicianRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 技师端上门服务接口：只能操作派给本人、且未被售后暂停的工单。 */
@Service
class TechnicianWorkOrderService implements TechnicianApi {

    private final WorkOrderStore workOrders;
    private final WorkOrderViews workOrderViews;
    private final WorkOrderExecution execution;
    private final WorkOrderFieldSupport support;

    TechnicianWorkOrderService(
            WorkOrderStore workOrders,
            WorkOrderViews workOrderViews,
            WorkOrderExecution execution,
            WorkOrderFieldSupport support) {
        this.workOrders = workOrders;
        this.workOrderViews = workOrderViews;
        this.execution = execution;
        this.support = support;
    }

    private ServiceTechnicianRow technician(long userId) {
        ServiceTechnicianRow t = workOrders.technicians.selectOne(new QueryWrapper<ServiceTechnicianRow>()
                .eq("user_id", userId)
                .eq("status", "ACTIVE")
                .last("LIMIT 1"));
        if (t == null) {
            throw new BizException(FulfillmentError.FUL_WORK_ORDER_NOT_FOUND);
        }
        return t;
    }

    /** 工单须派给本技师，且未被售后暂停（暂停时技师端不展示）。 */
    private ServiceWorkOrderRow assigned(long userId, String no) {
        ServiceTechnicianRow t = technician(userId);
        ServiceWorkOrderRow r = workOrders.require(no);
        if (!t.id.equals(r.technicianId) || r.holdBizNo != null) {
            throw new BizException(FulfillmentError.FUL_WORK_ORDER_NOT_FOUND);
        }
        return r;
    }

    @Override
    @Transactional(readOnly = true)
    public List<WorkOrderView> myWorkOrders(long technicianUserId, LocalDate date) {
        ServiceTechnicianRow t = technician(technicianUserId);
        return workOrders
                .orders
                .selectList(new QueryWrapper<ServiceWorkOrderRow>()
                        .eq("technician_id", t.id)
                        .eq(date != null, "scheduled_date", date)
                        .isNull("hold_biz_no")
                        .orderByAsc("window_start"))
                .stream()
                .map(workOrderViews::view)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public WorkOrderDetailView detail(long technicianUserId, String workOrderNo) {
        return support.detail(assigned(technicianUserId, workOrderNo), true);
    }

    @Override
    @Transactional
    public void start(long technicianUserId, String workOrderNo, GeoPoint at) {
        ServiceWorkOrderRow r = assigned(technicianUserId, workOrderNo);
        WorkOrderStore.Actor actor = WorkOrderStore.Actor.technician(r.technicianId);
        execution.start(r, null, actor, null);
    }

    @Override
    @Transactional(readOnly = true)
    public ProofUploadView presignProof(long technicianUserId, String workOrderNo, ProofUploadCommand cmd) {
        return support.presignFor(assigned(technicianUserId, workOrderNo), cmd);
    }

    @Override
    @Transactional
    public void addProof(long technicianUserId, String workOrderNo, ProofCommand cmd) {
        ServiceWorkOrderRow r = assigned(technicianUserId, workOrderNo);
        execution.addProof(r, cmd, WorkOrderStore.Actor.technician(r.technicianId));
    }

    @Override
    @Transactional
    public void complete(long technicianUserId, String workOrderNo, CompleteCommand cmd) {
        ServiceWorkOrderRow r = assigned(technicianUserId, workOrderNo);
        WorkOrderStore.Actor actor = WorkOrderStore.Actor.technician(r.technicianId);
        if (cmd.serialNo() != null && !cmd.serialNo().isBlank()) {
            execution.addProof(r, new ProofCommand("SERIAL_NO", null, cmd.serialNo(), null), actor);
        }
        execution.complete(r, actor, cmd.idempotencyKey(), true);
    }

    @Override
    @Transactional
    public void reportException(long technicianUserId, String workOrderNo, ExceptionCommand cmd) {
        ServiceWorkOrderRow r = assigned(technicianUserId, workOrderNo);
        WorkOrderStore.Actor actor = WorkOrderStore.Actor.technician(r.technicianId);
        support.applyException(r, cmd.type(), cmd.fileKeys(), cmd.remark(), cmd.idempotencyKey(), actor);
    }
}
