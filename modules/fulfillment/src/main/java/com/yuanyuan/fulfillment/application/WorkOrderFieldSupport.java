package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderDetailView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderLogView;
import com.yuanyuan.fulfillment.domain.WorkOrderRules;
import com.yuanyuan.fulfillment.infrastructure.ServiceTechnicianRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderLogRow;
import java.util.Arrays;
import java.util.List;
import org.springframework.stereotype.Component;

/** 技师端、买家端与运营后台共用的工单操作：详情、上传凭证、上报异常。不开事务，由调用方开。 */
@Component
class WorkOrderFieldSupport {

    private final WorkOrderStore workOrders;
    private final WorkOrderViews workOrderViews;
    private final WorkOrderExecution execution;
    private final FulfillmentStore s;
    private final ServiceProofFiles files;

    WorkOrderFieldSupport(
            WorkOrderStore workOrders,
            WorkOrderViews workOrderViews,
            WorkOrderExecution execution,
            FulfillmentStore s,
            ServiceProofFiles files) {
        this.workOrders = workOrders;
        this.workOrderViews = workOrderViews;
        this.execution = execution;
        this.s = s;
        this.files = files;
    }

    /** @param withAddress 买家本人、运营、已派给的技师才带地址（工单完成 90 天后对服务方不再开放，由调用方决定） */
    WorkOrderDetailView detail(ServiceWorkOrderRow r, boolean withAddress) {
        String line = null;
        if (withAddress) {
            var a = s.decrypt(r.addressSnapshot).address();
            line = String.join(
                    ", ",
                    Arrays.asList(a.street1(), a.city(), a.state() + " " + a.zip()).stream()
                            .filter(x -> x != null && !x.isBlank())
                            .toList());
        }
        ServiceTechnicianRow t = r.technicianId == null ? null : workOrders.technicians.selectById(r.technicianId);
        List<ProofView> proofs = workOrderViews.proofsOf(r.workOrderNo).stream()
                .map(p -> new ProofView(
                        p.proofType, p.fileKey, files.url(p.fileKey), p.content, FulfillmentStore.instant(p.createdAt)))
                .toList();
        List<WorkOrderLogView> logs = workOrders
                .logs
                .selectList(new QueryWrapper<WorkOrderLogRow>()
                        .eq("work_order_no", r.workOrderNo)
                        .orderByAsc("id"))
                .stream()
                .map(l -> new WorkOrderLogView(
                        l.action, l.toStatus, l.operatorType, FulfillmentStore.instant(l.createdAt), l.remark))
                .toList();
        return new WorkOrderDetailView(
                workOrderViews.view(r),
                line,
                t == null ? null : t.phoneMasked,
                r.noShowCount,
                r.rescheduleCount,
                r.reassignCount,
                proofs,
                logs);
    }

    ProofUploadView presignFor(ServiceWorkOrderRow r, ProofUploadCommand cmd) {
        if (WorkOrderStore.status(r).terminal()) {
            throw new BizException(FulfillmentError.FUL_WORK_ORDER_STATE);
        }
        return files.presign(r.workOrderNo, cmd);
    }

    void applyException(
            ServiceWorkOrderRow r,
            String type,
            List<String> files,
            String remark,
            String requestId,
            WorkOrderStore.Actor actor) {
        if ("BUYER_NO_SHOW".equals(type)) {
            execution.noShow(r, actor, requestId);
            return;
        }
        if (WorkOrderRules.failureNeedsPhoto(type) && (files == null || files.isEmpty())) {
            throw new BizException(FulfillmentError.FUL_PROOF_REQUIRED);
        }
        if (files != null) {
            files.forEach(f -> execution.addProof(r, new ProofCommand("SITE_PHOTO", f, null, null), actor));
        }
        execution.fail(r, type == null ? "OTHER" : type, actor, requestId, remark);
    }
}
