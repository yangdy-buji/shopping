package com.yuanyuan.web.admin.fulfillment;

import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.SlotView;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.CapacityCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.CompleteCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.CreateProviderCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ExceptionCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.LicenseCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProviderDetailView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProviderStatusUpdate;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ServiceAreaCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ServiceProviderAdminApi;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.TechnicianApi;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.TechnicianCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WindowCapacity;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderDetailView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderQuery;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“服务商管理”（页面 19）与“服务工单”（页面 36）（履约“上门服务履约”；迭代 6 切片 6A）。写操作记审计（只含编号，不含买家信息）。
 * 权限：fulfillment:service:provider（服务方、资质、区域、产能）、fulfillment:service:dispatch（派单、代约、代录、提货）、
 * fulfillment:service:technician（技师端，只能看派给自己的工单）。
 */
@Tag(name = "admin-service")
@RestController
@RequestMapping("/api/admin/v1/service")
class ServiceAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final ServiceProviderAdminApi admin;
    private final TechnicianApi technicians;
    private final AuditApi audit;

    ServiceAdminController(ServiceProviderAdminApi admin, TechnicianApi technicians, AuditApi audit) {
        this.admin = admin;
        this.technicians = technicians;
        this.audit = audit;
    }

    // ---------------------------------------------------------------- 响应（id 一律字符串）

    record SvcProviderRow(
            String id,
            String providerCode,
            String providerType,
            String name,
            String integrationMode,
            BigDecimal rating,
            int priority,
            String status,
            String suspendReason) {}

    record SvcLicenseRow(
            String id,
            String technicianId,
            String licenseType,
            String licenseNo,
            String issuingState,
            String scope,
            LocalDate validFrom,
            LocalDate validTo,
            String status) {}

    record SvcTechnicianRow(
            String id,
            String name,
            String phoneMasked,
            String userId,
            Set<String> skills,
            String homeZip,
            String status) {}

    record SvcProviderDetail(
            SvcProviderRow provider,
            String contactMasked,
            List<SvcLicenseRow> licenses,
            List<SvcTechnicianRow> technicians,
            List<ServiceAreaCommand> areas) {}

    record SvcCapacityRow(
            String id,
            LocalDate date,
            String windowCode,
            LocalTime start,
            LocalTime end,
            int capacity,
            int held,
            int booked,
            String status) {}

    record SvcSlotRow(
            String slotId,
            String providerId,
            LocalDate date,
            String windowCode,
            LocalTime start,
            LocalTime end,
            String timeZone,
            boolean available) {
        static SvcSlotRow of(SlotView s) {
            return new SvcSlotRow(
                    String.valueOf(s.slotId()),
                    String.valueOf(s.providerId()),
                    s.date(),
                    s.windowCode(),
                    s.start(),
                    s.end(),
                    s.timeZone(),
                    s.available());
        }
    }

    record SvcWorkOrderRow(
            String workOrderNo,
            String orderNo,
            String itemId,
            String serviceType,
            String title,
            String status,
            LocalDate scheduledDate,
            String windowCode,
            LocalTime windowStart,
            LocalTime windowEnd,
            String timeZone,
            String providerName,
            String technicianName,
            String failReason,
            String cancelReason,
            boolean onHold,
            String redoOf,
            String combinedWith,
            String deliveryNo,
            Instant completedAt,
            String providerId,
            String technicianId,
            String serviceZip) {
        static SvcWorkOrderRow of(WorkOrderView w, Long providerId, Long technicianId, String zip) {
            return new SvcWorkOrderRow(
                    w.workOrderNo(),
                    w.orderNo(),
                    String.valueOf(w.itemId()),
                    w.serviceType(),
                    w.title(),
                    w.status(),
                    w.scheduledDate(),
                    w.windowCode(),
                    w.windowStart(),
                    w.windowEnd(),
                    w.timeZone(),
                    w.providerName(),
                    w.technicianName(),
                    w.failReason(),
                    w.cancelReason(),
                    w.onHold(),
                    w.redoOf(),
                    w.combinedWith(),
                    w.deliveryNo(),
                    w.completedAt(),
                    providerId == null ? null : String.valueOf(providerId),
                    technicianId == null ? null : String.valueOf(technicianId),
                    zip);
        }
    }

    record SvcLogEntry(String action, String toStatus, String operatorType, Instant at, String remark) {}

    record SvcProofEntry(String proofType, String fileKey, String url, String content, Instant at) {}

    record SvcWorkOrderDetail(
            SvcWorkOrderRow workOrder,
            String addressLine,
            String technicianMaskedPhone,
            int noShowCount,
            int rescheduleCount,
            int reassignCount,
            List<SvcProofEntry> proofs,
            List<SvcLogEntry> timeline) {
        @Override
        public String toString() {
            return "SvcWorkOrderDetail[workOrder=" + workOrder + "]";
        }

        static SvcWorkOrderDetail of(WorkOrderDetailView d) {
            return new SvcWorkOrderDetail(
                    SvcWorkOrderRow.of(d.workOrder(), null, null, null),
                    d.addressLine(),
                    d.technicianMaskedPhone(),
                    d.noShowCount(),
                    d.rescheduleCount(),
                    d.reassignCount(),
                    d.proofs().stream()
                            .map(p -> new SvcProofEntry(p.proofType(), p.fileKey(), p.url(), p.content(), p.at()))
                            .toList(),
                    d.timeline().stream()
                            .map(l -> new SvcLogEntry(l.action(), l.toStatus(), l.operatorType(), l.at(), l.remark()))
                            .toList());
        }
    }

    record SvcIdResponse(String id) {}

    record SvcCountResponse(int count) {}

    // ---------------------------------------------------------------- 请求

    record SvcCreateProviderRequest(
            String providerCode,
            String providerType,
            String name,
            String contactPhone,
            String contactEmail,
            String integrationMode,
            Integer priority) {
        @Override
        public String toString() {
            return "SvcCreateProviderRequest[code=" + providerCode + "]";
        }
    }

    record SvcLicenseRequest(
            String technicianId,
            String licenseType,
            String licenseNo,
            String issuingState,
            String scope,
            String fileKey,
            LocalDate validFrom,
            LocalDate validTo) {}

    record SvcTechnicianRequest(
            String name, String phone, String userId, Set<String> skills, String homeZip, int dailyCapacity) {
        @Override
        public String toString() {
            return "SvcTechnicianRequest[skills=" + skills + "]";
        }
    }

    record SvcCapacityRequest(LocalDate from, LocalDate to, Set<DayOfWeek> weekdays, List<WindowCapacity> windows) {}

    record SvcReasonRequest(String reason) {}

    record SvcOpenRequest(boolean open) {}

    record SvcApproveRequest(boolean approved) {}

    record SvcDispatchRequest(String providerId, String technicianId) {}

    record SvcScheduleRequest(String slotId, String requestId) {}

    record SvcRecordRequest(
            String requestId,
            String status,
            String technicianId,
            List<String> fileKeys,
            String serialNo,
            String remark) {}

    record SvcProofRequest(String proofType, String fileKey, String content) {}

    record SvcProofUploadRequest(String contentType, long contentLength) {}

    record SvcProofUploadResponse(String fileKey, String putUrl, String contentType, Instant expiresAt) {
        static SvcProofUploadResponse of(ProofUploadView v) {
            return new SvcProofUploadResponse(v.fileKey(), v.putUrl(), v.contentType(), v.expiresAt());
        }
    }

    record SvcCompleteRequest(String serialNo, String requestId) {}

    record SvcExceptionRequest(String type, List<String> fileKeys, String remark, String requestId) {}

    // ---------------------------------------------------------------- 服务方

    @Operation(operationId = "adminServiceProviders", summary = "服务方列表")
    @RequirePermission({Permissions.FULFILLMENT_SERVICE_PROVIDER, Permissions.FULFILLMENT_SERVICE_DISPATCH})
    @GetMapping("/providers")
    List<SvcProviderRow> providers() {
        return admin.listProviders().stream().map(ServiceAdminController::row).toList();
    }

    private static SvcProviderRow row(com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProviderView p) {
        return new SvcProviderRow(
                String.valueOf(p.id()),
                p.providerCode(),
                p.providerType(),
                p.name(),
                p.integrationMode(),
                p.rating(),
                p.priority(),
                p.status(),
                p.suspendReason());
    }

    @Operation(operationId = "adminServiceProviderCreate", summary = "新建服务方（PENDING_REVIEW，基础资质审核后恢复才接单）")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_PROVIDER)
    @PostMapping("/providers")
    SvcIdResponse create(@RequestBody SvcCreateProviderRequest r, HttpServletRequest http) {
        long id = admin.createProvider(new CreateProviderCommand(
                r.providerCode(),
                r.providerType(),
                SELLER,
                r.name(),
                r.contactPhone(),
                r.contactEmail(),
                r.integrationMode(),
                r.priority()));
        record(http, "service:provider:create", "SERVICE_PROVIDER", String.valueOf(id), Map.of());
        return new SvcIdResponse(String.valueOf(id));
    }

    @Operation(operationId = "adminServiceProviderDetail", summary = "服务方详情（资质、技师、区域）")
    @RequirePermission({Permissions.FULFILLMENT_SERVICE_PROVIDER, Permissions.FULFILLMENT_SERVICE_DISPATCH})
    @GetMapping("/providers/{id}")
    SvcProviderDetail provider(@PathVariable long id) {
        ProviderDetailView d = admin.getProvider(id);
        return new SvcProviderDetail(
                row(d.provider()),
                d.contactMasked(),
                d.licenses().stream()
                        .map(l -> new SvcLicenseRow(
                                String.valueOf(l.id()),
                                l.technicianId() == null ? null : String.valueOf(l.technicianId()),
                                l.licenseType(),
                                l.licenseNo(),
                                l.issuingState(),
                                l.scope(),
                                l.validFrom(),
                                l.validTo(),
                                l.status()))
                        .toList(),
                d.technicians().stream()
                        .map(t -> new SvcTechnicianRow(
                                String.valueOf(t.id()),
                                t.name(),
                                t.phoneMasked(),
                                t.userId() == null ? null : String.valueOf(t.userId()),
                                t.skills(),
                                t.homeZip(),
                                t.status()))
                        .toList(),
                d.areas());
    }

    @Operation(operationId = "adminServiceLicenseSubmit", summary = "登记资质")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_PROVIDER)
    @PostMapping("/providers/{id}/licenses")
    SvcIdResponse license(@PathVariable long id, @RequestBody SvcLicenseRequest r, HttpServletRequest http) {
        long lid = admin.submitLicense(
                id,
                new LicenseCommand(
                        r.technicianId() == null ? null : Long.parseLong(r.technicianId()),
                        r.licenseType(),
                        r.licenseNo(),
                        r.issuingState(),
                        r.scope(),
                        r.fileKey(),
                        r.validFrom(),
                        r.validTo()));
        record(http, "service:license:submit", "SERVICE_PROVIDER", String.valueOf(id), Map.of("licenseId", lid));
        return new SvcIdResponse(String.valueOf(lid));
    }

    @Operation(operationId = "adminServiceLicenseReview", summary = "审核资质")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_PROVIDER)
    @PostMapping("/licenses/{licenseId}/review")
    void review(@PathVariable long licenseId, @RequestBody SvcApproveRequest r, HttpServletRequest http) {
        admin.reviewLicense(licenseId, r.approved(), Auth.admin(http).accountId());
        record(
                http,
                "service:license:review",
                "PROVIDER_LICENSE",
                String.valueOf(licenseId),
                Map.of("approved", r.approved()));
    }

    @Operation(operationId = "adminServiceTechnicianAdd", summary = "添加技师")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_PROVIDER)
    @PostMapping("/providers/{id}/technicians")
    SvcIdResponse technician(@PathVariable long id, @RequestBody SvcTechnicianRequest r, HttpServletRequest http) {
        long tid = admin.addTechnician(
                id,
                new TechnicianCommand(
                        r.name(),
                        r.phone(),
                        r.userId() == null || r.userId().isBlank() ? null : Long.parseLong(r.userId()),
                        r.skills(),
                        r.homeZip(),
                        r.dailyCapacity()));
        record(http, "service:technician:add", "SERVICE_PROVIDER", String.valueOf(id), Map.of("technicianId", tid));
        return new SvcIdResponse(String.valueOf(tid));
    }

    @Operation(operationId = "adminServiceAreasSave", summary = "保存服务区域（整体替换）")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_PROVIDER)
    @PutMapping("/providers/{id}/areas")
    void areas(@PathVariable long id, @RequestBody List<ServiceAreaCommand> areas, HttpServletRequest http) {
        admin.saveAreas(id, areas);
        record(http, "service:area:save", "SERVICE_PROVIDER", String.valueOf(id), Map.of("count", areas.size()));
    }

    @Operation(operationId = "adminServiceCapacitySave", summary = "批量设置产能")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_PROVIDER)
    @PutMapping("/providers/{id}/capacity")
    SvcCountResponse capacity(@PathVariable long id, @RequestBody SvcCapacityRequest r, HttpServletRequest http) {
        int n = admin.saveCapacity(id, new CapacityCommand(r.from(), r.to(), r.weekdays(), r.windows()));
        record(http, "service:capacity:save", "SERVICE_PROVIDER", String.valueOf(id), Map.of("slots", n));
        return new SvcCountResponse(n);
    }

    @Operation(operationId = "adminServiceCapacityList", summary = "产能时段")
    @RequirePermission({Permissions.FULFILLMENT_SERVICE_PROVIDER, Permissions.FULFILLMENT_SERVICE_DISPATCH})
    @GetMapping("/providers/{id}/capacity")
    List<SvcCapacityRow> capacityList(
            @PathVariable long id,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        return admin.listCapacity(id, from, to).stream()
                .map(c -> new SvcCapacityRow(
                        String.valueOf(c.id()),
                        c.date(),
                        c.windowCode(),
                        c.start(),
                        c.end(),
                        c.capacity(),
                        c.held(),
                        c.booked(),
                        c.status()))
                .toList();
    }

    @Operation(operationId = "adminServiceSlotOpen", summary = "开关时段")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_PROVIDER)
    @PostMapping("/slots/{slotId}/open")
    void slotOpen(@PathVariable long slotId, @RequestBody SvcOpenRequest r, HttpServletRequest http) {
        admin.setSlotOpen(slotId, r.open());
        record(http, "service:slot:open", "SERVICE_SLOT", String.valueOf(slotId), Map.of("open", r.open()));
    }

    @Operation(operationId = "adminServiceProviderSuspend", summary = "暂停（已派未开工转人工改派）")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_PROVIDER)
    @PostMapping("/providers/{id}/suspend")
    SvcCountResponse suspend(@PathVariable long id, @RequestBody SvcReasonRequest r, HttpServletRequest http) {
        int n = admin.suspend(id, r.reason());
        record(http, "service:provider:suspend", "SERVICE_PROVIDER", String.valueOf(id), Map.of("affected", n));
        return new SvcCountResponse(n);
    }

    @Operation(operationId = "adminServiceProviderResume", summary = "启用或恢复（基础资质须有效）")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_PROVIDER)
    @PostMapping("/providers/{id}/resume")
    void resume(@PathVariable long id, HttpServletRequest http) {
        admin.resume(id);
        record(http, "service:provider:resume", "SERVICE_PROVIDER", String.valueOf(id), Map.of());
    }

    // ---------------------------------------------------------------- 工单

    @Operation(
            operationId = "adminServiceWorkOrders",
            summary = "工单看板（queue：PENDING_DISPATCH / OVERDUE_SCHEDULE / EXCEPTION / TODAY）")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_DISPATCH)
    @GetMapping("/work-orders")
    PageResult<SvcWorkOrderRow> workOrders(
            @RequestParam(required = false) String queue,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) Long providerId,
            @RequestParam(required = false) LocalDate date,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return admin.listWorkOrders(new WorkOrderQuery(queue, status, orderNo, providerId, date, page, size))
                .map(r -> SvcWorkOrderRow.of(r.workOrder(), r.providerId(), r.technicianId(), r.serviceZip()));
    }

    @Operation(operationId = "adminServiceWorkOrderDetail", summary = "工单详情（地址只在派单后展示）")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_DISPATCH)
    @GetMapping("/work-orders/{no}")
    SvcWorkOrderDetail workOrder(@PathVariable String no) {
        return SvcWorkOrderDetail.of(admin.workOrderDetail(no));
    }

    @Operation(operationId = "adminServiceWorkOrderSlots", summary = "工单可约时段")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_DISPATCH)
    @GetMapping("/work-orders/{no}/slots")
    List<SvcSlotRow> slots(@PathVariable String no, @RequestParam(defaultValue = "21") int days) {
        return admin.slotsFor(no, null, days).stream().map(SvcSlotRow::of).toList();
    }

    @Operation(operationId = "adminServiceWorkOrderDispatch", summary = "手工派单或改派")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_DISPATCH)
    @PostMapping("/work-orders/{no}/dispatch")
    SvcWorkOrderRow dispatch(@PathVariable String no, @RequestBody SvcDispatchRequest r, HttpServletRequest http) {
        WorkOrderView v = admin.dispatch(
                no,
                Long.parseLong(r.providerId()),
                r.technicianId() == null || r.technicianId().isBlank() ? null : Long.parseLong(r.technicianId()),
                Auth.admin(http).accountId());
        record(http, "service:workorder:dispatch", "WORK_ORDER", no, Map.of("providerId", r.providerId()));
        return SvcWorkOrderRow.of(v, null, null, null);
    }

    @Operation(operationId = "adminServiceWorkOrderSchedule", summary = "代约或改约（不受 24 小时限制）")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_DISPATCH)
    @PostMapping("/work-orders/{no}/schedule")
    SvcWorkOrderRow schedule(@PathVariable String no, @RequestBody SvcScheduleRequest r, HttpServletRequest http) {
        WorkOrderView v = admin.scheduleByOps(
                no, Long.parseLong(r.slotId()), Auth.admin(http).accountId(), r.requestId());
        record(http, "service:workorder:schedule", "WORK_ORDER", no, Map.of("slotId", r.slotId()));
        return SvcWorkOrderRow.of(v, null, null, null);
    }

    @Operation(operationId = "adminServiceWorkOrderProofUpload", summary = "代录：签发凭证照片的预签名上传")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_DISPATCH)
    @PostMapping("/work-orders/{no}/proof-uploads")
    SvcProofUploadResponse opsProofUpload(@PathVariable String no, @RequestBody SvcProofUploadRequest r) {
        return SvcProofUploadResponse.of(
                admin.presignProof(no, new ProofUploadCommand(r.contentType(), r.contentLength())));
    }

    @Operation(operationId = "adminServiceWorkOrderRecord", summary = "代录开工、完工、爽约或失败（requestId 幂等）")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_DISPATCH)
    @PostMapping("/work-orders/{no}/record")
    SvcWorkOrderRow recordStatus(@PathVariable String no, @RequestBody SvcRecordRequest r, HttpServletRequest http) {
        WorkOrderView v = admin.recordOnBehalf(
                no,
                new ProviderStatusUpdate(
                        r.requestId(),
                        r.status(),
                        r.technicianId() == null || r.technicianId().isBlank()
                                ? null
                                : Long.parseLong(r.technicianId()),
                        r.fileKeys(),
                        r.serialNo(),
                        r.remark(),
                        null),
                Auth.admin(http).accountId());
        record(http, "service:workorder:record", "WORK_ORDER", no, Map.of("status", String.valueOf(r.status())));
        return SvcWorkOrderRow.of(v, null, null, null);
    }

    @Operation(operationId = "adminServiceDeliveryPickup", summary = "代录服务方到仓提货（发货单出库）")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_DISPATCH)
    @PostMapping("/deliveries/{deliveryNo}/pickup")
    void pickup(@PathVariable String deliveryNo, HttpServletRequest http) {
        admin.confirmPickup(deliveryNo, Auth.admin(http).accountId());
        record(http, "service:delivery:pickup", "DELIVERY", deliveryNo, Map.of());
    }

    // ---------------------------------------------------------------- 技师端（手机网页）

    @Operation(operationId = "adminTechnicianWorkOrders", summary = "我的工单")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_TECHNICIAN)
    @GetMapping("/technician/work-orders")
    List<SvcWorkOrderRow> mine(@RequestParam(required = false) LocalDate date, HttpServletRequest http) {
        return technicians.myWorkOrders(Auth.admin(http).accountId(), date).stream()
                .map(v -> SvcWorkOrderRow.of(v, null, null, null))
                .toList();
    }

    @Operation(operationId = "adminTechnicianWorkOrderDetail", summary = "工单详情（导航用地址）")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_TECHNICIAN)
    @GetMapping("/technician/work-orders/{no}")
    SvcWorkOrderDetail mineDetail(@PathVariable String no, HttpServletRequest http) {
        return SvcWorkOrderDetail.of(technicians.detail(Auth.admin(http).accountId(), no));
    }

    @Operation(operationId = "adminTechnicianStart", summary = "开工")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_TECHNICIAN)
    @PostMapping("/technician/work-orders/{no}/start")
    void start(@PathVariable String no, HttpServletRequest http) {
        technicians.start(Auth.admin(http).accountId(), no, null);
    }

    @Operation(operationId = "adminTechnicianProofUpload", summary = "技师端：签发凭证照片的预签名上传")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_TECHNICIAN)
    @PostMapping("/technician/work-orders/{no}/proof-uploads")
    SvcProofUploadResponse proofUpload(
            @PathVariable String no, @RequestBody SvcProofUploadRequest r, HttpServletRequest http) {
        return SvcProofUploadResponse.of(technicians.presignProof(
                Auth.admin(http).accountId(), no, new ProofUploadCommand(r.contentType(), r.contentLength())));
    }

    @Operation(operationId = "adminTechnicianProof", summary = "登记凭证（照片先直传对象存储）")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_TECHNICIAN)
    @PostMapping("/technician/work-orders/{no}/proofs")
    void proof(@PathVariable String no, @RequestBody SvcProofRequest r, HttpServletRequest http) {
        technicians.addProof(
                Auth.admin(http).accountId(), no, new ProofCommand(r.proofType(), r.fileKey(), r.content(), null));
    }

    @Operation(operationId = "adminTechnicianComplete", summary = "完工（完工照片 + 签名）")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_TECHNICIAN)
    @PostMapping("/technician/work-orders/{no}/complete")
    void complete(@PathVariable String no, @RequestBody SvcCompleteRequest r, HttpServletRequest http) {
        technicians.complete(Auth.admin(http).accountId(), no, new CompleteCommand(r.serialNo(), r.requestId()));
    }

    @Operation(operationId = "adminTechnicianException", summary = "上报爽约或现场不具备条件")
    @RequirePermission(Permissions.FULFILLMENT_SERVICE_TECHNICIAN)
    @PostMapping("/technician/work-orders/{no}/exception")
    void exception(@PathVariable String no, @RequestBody SvcExceptionRequest r, HttpServletRequest http) {
        technicians.reportException(
                Auth.admin(http).accountId(),
                no,
                new ExceptionCommand(r.type(), r.fileKeys(), r.remark(), r.requestId()));
    }

    private void record(
            HttpServletRequest http, String action, String type, String target, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                Auth.admin(http).accountId(),
                SELLER,
                action,
                type,
                target,
                detail,
                null,
                http.getRemoteAddr()));
    }
}
