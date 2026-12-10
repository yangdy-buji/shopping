package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.events.fulfillment.ProviderLicenseExpiring;
import com.yuanyuan.events.fulfillment.ProviderSuspended;
import com.yuanyuan.events.fulfillment.WorkOrderScheduleOverdue;
import com.yuanyuan.events.fulfillment.WorkOrderVisitUpcoming;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.BuyerServiceApi;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.CapacityCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.CapacitySlotView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.CompleteCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.CreateProviderCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ExceptionCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.GeoPoint;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.LicenseCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.LicenseView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofExportView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProviderDetailView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProviderStatusUpdate;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProviderView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ScheduleCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ServiceAreaCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ServiceProviderAdminApi;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.TechnicianApi;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.TechnicianCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.TechnicianView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WindowCapacity;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderDetailView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderLogView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderQuery;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderRowView;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.fulfillment.domain.WorkOrderRules;
import com.yuanyuan.fulfillment.infrastructure.ProviderLicenseRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceAreaRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceCapacitySlotRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceProviderRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceTechnicianRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderLogRow;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 上门服务接口实现：交易与售后的 {@link ServiceAppointmentApi}、买家端、技师端与运营后台（迭代 6 切片 6A）。 */
@Service
class ServiceAppointmentService
        implements ServiceAppointmentApi, BuyerServiceApi, TechnicianApi, ServiceProviderAdminApi {

    private static final Set<String> PROVIDER_TYPES = Set.of("SELF", "THIRD_PARTY");
    private static final Set<String> MODES = Set.of("APP", "MANUAL");

    private final WorkOrderStore workOrders;
    private final WorkOrderViews workOrderViews;
    private final WorkOrderDispatch dispatch;
    private final WorkOrderScheduling scheduling;
    private final WorkOrderExecution execution;
    private final WorkOrderDelivery providerDelivery;
    private final ServiceSlots slots;
    private final FulfillmentStore s;
    private final SecretCipher cipher;
    private final ServiceProofFiles files;
    private final ServiceProofPurge purge;
    private final TransactionTemplate tx;

    ServiceAppointmentService(
            WorkOrderStore workOrders,
            WorkOrderViews workOrderViews,
            WorkOrderDispatch dispatch,
            WorkOrderScheduling scheduling,
            WorkOrderExecution execution,
            WorkOrderDelivery providerDelivery,
            ServiceSlots slots,
            FulfillmentStore s,
            SecretCipher cipher,
            ServiceProofFiles files,
            ServiceProofPurge purge,
            TransactionTemplate tx) {
        this.workOrders = workOrders;
        this.workOrderViews = workOrderViews;
        this.dispatch = dispatch;
        this.scheduling = scheduling;
        this.execution = execution;
        this.providerDelivery = providerDelivery;
        this.tx = tx;
        this.slots = slots;
        this.s = s;
        this.cipher = cipher;
        this.files = files;
        this.purge = purge;
    }

    // ================================================================ 交易 / 售后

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

    // ================================================================ 买家端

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
        return detail(owned(buyerId, workOrderNo), true);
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

    /** @param withAddress 买家本人、运营、已派给的技师才带地址（工单完成 90 天后对服务方不再开放，由调用方决定） */
    private WorkOrderDetailView detail(ServiceWorkOrderRow r, boolean withAddress) {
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

    // ================================================================ 技师端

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
        return detail(assigned(technicianUserId, workOrderNo), true);
    }

    @Override
    @Transactional
    public void start(long technicianUserId, String workOrderNo, GeoPoint at) {
        ServiceWorkOrderRow r = assigned(technicianUserId, workOrderNo);
        WorkOrderStore.Actor actor = WorkOrderStore.Actor.technician(r.technicianId);
        execution.start(r, null, actor, null);
    }

    private ProofUploadView presignFor(ServiceWorkOrderRow r, ProofUploadCommand cmd) {
        if (WorkOrderStore.status(r).terminal()) {
            throw new BizException(FulfillmentError.FUL_WORK_ORDER_STATE);
        }
        return files.presign(r.workOrderNo, cmd);
    }

    @Override
    @Transactional(readOnly = true)
    public ProofUploadView presignProof(long technicianUserId, String workOrderNo, ProofUploadCommand cmd) {
        return presignFor(assigned(technicianUserId, workOrderNo), cmd);
    }

    @Override
    @Transactional(readOnly = true)
    public ProofUploadView presignProof(String workOrderNo, ProofUploadCommand cmd) {
        return presignFor(workOrders.require(workOrderNo), cmd);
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
        applyException(r, cmd.type(), cmd.fileKeys(), cmd.remark(), cmd.idempotencyKey(), actor);
    }

    private void applyException(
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

    // ================================================================ 运营后台

    private static ProviderView view(ServiceProviderRow p) {
        return new ProviderView(
                p.id,
                p.providerCode,
                p.providerType,
                p.name,
                p.integrationMode,
                p.rating,
                p.priority,
                p.status,
                p.suspendReason);
    }

    private ServiceProviderRow provider(long id) {
        ServiceProviderRow p = slots.providers.selectById(id);
        if (p == null) {
            throw new BizException(FulfillmentError.FUL_PROVIDER_NOT_FOUND);
        }
        return p;
    }

    @Override
    @Transactional
    public long createProvider(CreateProviderCommand c) {
        if (c.providerCode() == null
                || c.providerCode().isBlank()
                || c.name() == null
                || c.name().isBlank()
                || !PROVIDER_TYPES.contains(c.providerType())
                || !MODES.contains(c.integrationMode())) {
            throw new BizException(FulfillmentError.FUL_PROVIDER_INVALID);
        }
        boolean dup = slots.providers.selectCount(
                        new QueryWrapper<ServiceProviderRow>().eq("provider_code", c.providerCode()))
                > 0;
        if (dup) {
            throw new BizException(FulfillmentError.FUL_PROVIDER_INVALID);
        }
        ServiceProviderRow p = new ServiceProviderRow();
        p.id = s.ids.nextId();
        p.providerCode = c.providerCode().trim();
        p.providerType = c.providerType();
        p.sellerId = c.sellerId();
        p.name = c.name().trim();
        p.contactCipher = cipher.encrypt(FulfillmentStore.json(Map.of(
                        "phone", c.contactPhone() == null ? "" : c.contactPhone(),
                        "email", c.contactEmail() == null ? "" : c.contactEmail()))
                .getBytes(StandardCharsets.UTF_8));
        p.integrationMode = c.integrationMode();
        p.rating = BigDecimal.valueOf(5);
        p.priority = c.priority() == null ? ("SELF".equals(c.providerType()) ? 10 : 100) : c.priority();
        p.status = "PENDING_REVIEW";
        p.version = 0;
        p.createdAt = s.nowLdt();
        p.updatedAt = p.createdAt;
        slots.providers.insert(p);
        return p.id;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProviderView> listProviders() {
        return slots.providers.selectList(new QueryWrapper<ServiceProviderRow>().orderByAsc("priority", "id")).stream()
                .map(ServiceAppointmentService::view)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ProviderDetailView getProvider(long providerId) {
        ServiceProviderRow p = provider(providerId);
        Map<String, String> contact = FulfillmentStore.JSON.readValue(
                new String(cipher.decrypt(p.contactCipher), StandardCharsets.UTF_8),
                new tools.jackson.core.type.TypeReference<Map<String, String>>() {});
        String masked = PiiMasker.maskPhone(contact.getOrDefault("phone", "")) + " / "
                + PiiMasker.maskEmail(contact.getOrDefault("email", ""));
        List<LicenseView> licenses = slots
                .licenses
                .selectList(new QueryWrapper<ProviderLicenseRow>()
                        .eq("provider_id", providerId)
                        .orderByAsc("id"))
                .stream()
                .map(l -> new LicenseView(
                        l.id,
                        l.technicianId,
                        l.licenseType,
                        l.licenseNo,
                        l.issuingState,
                        l.scope,
                        l.fileKey,
                        l.validFrom,
                        l.validTo,
                        l.status))
                .toList();
        List<TechnicianView> techs = workOrders
                .technicians
                .selectList(new QueryWrapper<ServiceTechnicianRow>()
                        .eq("provider_id", providerId)
                        .orderByAsc("id"))
                .stream()
                .map(t -> new TechnicianView(
                        t.id,
                        t.name,
                        t.phoneMasked,
                        t.userId,
                        new LinkedHashSet<>(Arrays.asList(t.skills.split(","))),
                        t.homeZip,
                        t.status))
                .toList();
        List<ServiceAreaCommand> areas = slots
                .areas
                .selectList(new QueryWrapper<ServiceAreaRow>()
                        .eq("provider_id", providerId)
                        .orderByAsc("zip_prefix", "service_type"))
                .stream()
                .map(a -> new ServiceAreaCommand(a.zipPrefix, a.serviceType, a.timeZone, a.leadDays))
                .toList();
        return new ProviderDetailView(view(p), masked, licenses, techs, areas);
    }

    @Override
    @Transactional
    public long submitLicense(long providerId, LicenseCommand c) {
        provider(providerId);
        if (c.licenseType() == null
                || c.licenseNo() == null
                || c.validFrom() == null
                || c.validTo() == null
                || c.validTo().isBefore(c.validFrom())) {
            throw new BizException(FulfillmentError.FUL_PROVIDER_INVALID);
        }
        ProviderLicenseRow l = new ProviderLicenseRow();
        l.id = s.ids.nextId();
        l.providerId = providerId;
        l.technicianId = c.technicianId();
        l.licenseType = c.licenseType();
        l.licenseNo = c.licenseNo();
        l.issuingState = c.issuingState();
        l.scope = c.scope();
        l.fileKey = c.fileKey();
        l.validFrom = c.validFrom();
        l.validTo = c.validTo();
        l.status = "PENDING_REVIEW";
        l.version = 0;
        l.createdAt = s.nowLdt();
        l.updatedAt = l.createdAt;
        slots.licenses.insert(l);
        return l.id;
    }

    @Override
    @Transactional
    public void reviewLicense(long licenseId, boolean approved, long operatorId) {
        ProviderLicenseRow l = slots.licenses.selectById(licenseId);
        if (l == null) {
            throw new BizException(FulfillmentError.FUL_PROVIDER_NOT_FOUND);
        }
        l.status = approved ? ServiceSlots.VALID : "REJECTED";
        l.reviewedBy = operatorId;
        l.updatedAt = s.nowLdt();
        slots.licenses.updateById(l);
    }

    @Override
    @Transactional
    public long addTechnician(long providerId, TechnicianCommand c) {
        provider(providerId);
        if (c.name() == null || c.name().isBlank() || c.phone() == null || c.skills() == null || c.homeZip() == null) {
            throw new BizException(FulfillmentError.FUL_PROVIDER_INVALID);
        }
        ServiceTechnicianRow t = new ServiceTechnicianRow();
        t.id = s.ids.nextId();
        t.providerId = providerId;
        t.name = c.name().trim();
        t.phoneCipher = cipher.encrypt(c.phone().getBytes(StandardCharsets.UTF_8));
        t.phoneMasked = PiiMasker.maskPhone(c.phone());
        t.userId = c.userId();
        t.skills = String.join(",", c.skills());
        t.homeZip = c.homeZip();
        t.dailyCapacity = c.dailyCapacity() <= 0 ? 4 : c.dailyCapacity();
        t.status = "ACTIVE";
        t.version = 0;
        t.createdAt = s.nowLdt();
        t.updatedAt = t.createdAt;
        workOrders.technicians.insert(t);
        return t.id;
    }

    /** 整体替换服务区域。 */
    @Override
    @Transactional
    public void saveAreas(long providerId, List<ServiceAreaCommand> areas) {
        provider(providerId);
        for (ServiceAreaCommand a : areas) {
            boolean zipOk = a.zipPrefix() != null && a.zipPrefix().matches("\\d{3}|\\d{5}");
            boolean tzOk = a.timeZone() != null
                    && java.time.ZoneId.getAvailableZoneIds().contains(a.timeZone());
            if (!zipOk || !tzOk || a.serviceType() == null) {
                throw new BizException(FulfillmentError.FUL_PROVIDER_INVALID);
            }
        }
        slots.areas.delete(new QueryWrapper<ServiceAreaRow>().eq("provider_id", providerId));
        for (ServiceAreaCommand a : areas) {
            ServiceAreaRow r = new ServiceAreaRow();
            r.id = s.ids.nextId();
            r.providerId = providerId;
            r.zipPrefix = a.zipPrefix();
            r.serviceType = a.serviceType();
            r.timeZone = a.timeZone();
            r.leadDays = Math.max(0, a.leadDays());
            r.status = ServiceSlots.ACTIVE;
            r.createdAt = s.nowLdt();
            r.updatedAt = r.createdAt;
            slots.areas.insert(r);
        }
    }

    @Override
    @Transactional
    public int saveCapacity(long providerId, CapacityCommand c) {
        provider(providerId);
        if (c.from() == null
                || c.to() == null
                || c.to().isBefore(c.from())
                || ChronoUnit.DAYS.between(c.from(), c.to()) > 180
                || c.windows() == null
                || c.windows().isEmpty()) {
            throw new BizException(FulfillmentError.FUL_PROVIDER_INVALID);
        }
        int n = 0;
        for (LocalDate d = c.from(); !d.isAfter(c.to()); d = d.plusDays(1)) {
            DayOfWeek dow = d.getDayOfWeek();
            if (c.weekdays() != null && !c.weekdays().isEmpty() && !c.weekdays().contains(dow)) {
                continue;
            }
            for (WindowCapacity win : c.windows()) {
                if (win.windowCode() == null
                        || win.start() == null
                        || win.end() == null
                        || !win.end().isAfter(win.start())
                        || win.capacity() < 0) {
                    throw new BizException(FulfillmentError.FUL_PROVIDER_INVALID);
                }
                ServiceCapacitySlotRow r = slots.slots.selectOne(new QueryWrapper<ServiceCapacitySlotRow>()
                        .eq("provider_id", providerId)
                        .eq("service_date", d)
                        .eq("window_code", win.windowCode()));
                if (r == null) {
                    r = new ServiceCapacitySlotRow();
                    r.id = s.ids.nextId();
                    r.providerId = providerId;
                    r.serviceDate = d;
                    r.windowCode = win.windowCode();
                    r.windowStart = win.start();
                    r.windowEnd = win.end();
                    r.capacity = win.capacity();
                    r.held = 0;
                    r.booked = 0;
                    r.status = ServiceSlots.SLOT_OPEN;
                    r.version = 0;
                    r.createdAt = s.nowLdt();
                    r.updatedAt = r.createdAt;
                    slots.slots.insert(r);
                } else {
                    slots.slots.update(
                            null,
                            new UpdateWrapper<ServiceCapacitySlotRow>()
                                    .setSql("capacity = GREATEST(held + booked, {0})", win.capacity())
                                    .set("window_start", win.start())
                                    .set("window_end", win.end())
                                    .set("updated_at", s.nowLdt())
                                    .setSql("version = version + 1")
                                    .eq("id", r.id));
                }
                n++;
            }
        }
        return n;
    }

    @Override
    @Transactional(readOnly = true)
    public List<CapacitySlotView> listCapacity(long providerId, LocalDate from, LocalDate to) {
        return slots
                .slots
                .selectList(new QueryWrapper<ServiceCapacitySlotRow>()
                        .eq("provider_id", providerId)
                        .ge(from != null, "service_date", from)
                        .le(to != null, "service_date", to)
                        .orderByAsc("service_date", "window_start")
                        .last("LIMIT 500"))
                .stream()
                .map(r -> new CapacitySlotView(
                        r.id,
                        r.serviceDate,
                        r.windowCode,
                        r.windowStart,
                        r.windowEnd,
                        r.capacity,
                        r.held,
                        r.booked,
                        r.status))
                .toList();
    }

    @Override
    @Transactional
    public void setSlotOpen(long slotId, boolean open) {
        slots.slots.update(
                null,
                new UpdateWrapper<ServiceCapacitySlotRow>()
                        .set("status", open ? ServiceSlots.SLOT_OPEN : "CLOSED")
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("id", slotId));
    }

    @Override
    @Transactional
    public int suspend(long providerId, String reason) {
        return suspendInternal(provider(providerId), reason == null || reason.isBlank() ? "MANUAL" : reason);
    }

    /** 停派：已派未开工的工单转人工改派（清空服务方、回 SCHEDULED），发 ProviderSuspended。 */
    int suspendInternal(ServiceProviderRow p, String reason) {
        if ("SUSPENDED".equals(p.status)) {
            return 0;
        }
        p.status = "SUSPENDED";
        p.suspendReason = reason;
        p.updatedAt = s.nowLdt();
        slots.providers.updateById(p);
        List<ServiceWorkOrderRow> affected = workOrders.orders.selectList(new QueryWrapper<ServiceWorkOrderRow>()
                .eq("provider_id", p.id)
                .in("status", WorkOrderStatus.SCHEDULED.name(), WorkOrderStatus.DISPATCHED.name())
                .isNull("combined_with"));
        for (ServiceWorkOrderRow r : affected) {
            dispatch.reassign(r, "PROVIDER_SUSPENDED", WorkOrderStore.Actor.SYSTEM);
        }
        s.publish(new ProviderSuspended(
                DomainEvent.newEventId(),
                String.valueOf(p.id),
                s.now(),
                p.id,
                reason,
                affected.size(),
                FulfillmentStore.NO_BIZ_CODE));
        return affected.size();
    }

    @Override
    @Transactional
    public void resume(long providerId) {
        ServiceProviderRow p = provider(providerId);
        if (!slots.licensesValid(providerId, null, Set.of())) {
            throw new BizException(FulfillmentError.FUL_LICENSE_INVALID);
        }
        p.status = ServiceSlots.ACTIVE;
        p.suspendReason = null;
        p.updatedAt = s.nowLdt();
        slots.providers.update(
                null,
                new UpdateWrapper<ServiceProviderRow>()
                        .set("status", ServiceSlots.ACTIVE)
                        .set("suspend_reason", null)
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("id", providerId));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<WorkOrderRowView> listWorkOrders(WorkOrderQuery q) {
        QueryWrapper<ServiceWorkOrderRow> qw = new QueryWrapper<ServiceWorkOrderRow>()
                .eq(q.status() != null && !q.status().isBlank(), "status", q.status())
                .eq(q.orderNo() != null && !q.orderNo().isBlank(), "order_no", q.orderNo())
                .eq(q.providerId() != null, "provider_id", q.providerId())
                .eq(q.date() != null, "scheduled_date", q.date());
        LocalDateTime now = s.nowLdt();
        if ("PENDING_DISPATCH".equals(q.queue())) {
            qw.eq("status", WorkOrderStatus.SCHEDULED.name());
        } else if ("OVERDUE_SCHEDULE".equals(q.queue())) {
            qw.eq("status", WorkOrderStatus.PENDING_SCHEDULE.name())
                    .isNotNull("goods_delivered_at")
                    .le("goods_delivered_at", now.minus(workOrders.remindAfter()));
        } else if ("EXCEPTION".equals(q.queue())) {
            qw.and(x -> x.eq("status", WorkOrderStatus.FAILED.name())
                    .or()
                    .isNotNull("hold_biz_no")
                    .or()
                    .gt("reassign_count", 0));
        } else if ("TODAY".equals(q.queue())) {
            qw.eq("scheduled_date", slots.today());
        }
        int size = q.size() <= 0 ? 20 : Math.min(q.size(), 100);
        int page = Math.max(1, q.page());
        // 项目没有装 MyBatis-Plus 分页插件：selectPage 不加 LIMIT、total 恒为 0（变更 iteration-5 #558），计数与取页分两条
        long total = workOrders.orders.selectCount(qw);
        qw.orderByDesc("id").last("LIMIT " + size + " OFFSET " + ((long) (page - 1) * size));
        List<WorkOrderRowView> rows = workOrders.orders.selectList(qw).stream()
                .map(r -> new WorkOrderRowView(workOrderViews.view(r), r.providerId, r.technicianId, r.serviceZip))
                .toList();
        return new PageResult<>(rows, total, page, size);
    }

    @Override
    @Transactional(readOnly = true)
    public WorkOrderDetailView workOrderDetail(String workOrderNo) {
        ServiceWorkOrderRow r = workOrders.require(workOrderNo);
        return detail(r, WorkOrderStore.status(r) != WorkOrderStatus.PENDING_SCHEDULE);
    }

    @Override
    @Transactional
    public WorkOrderView dispatch(String workOrderNo, long providerId, Long technicianId, long operatorId) {
        return dispatch.manualDispatch(
                workOrders.require(workOrderNo), providerId, technicianId, WorkOrderStore.Actor.ops(operatorId));
    }

    @Override
    @Transactional
    public WorkOrderView scheduleByOps(String workOrderNo, long slotId, long operatorId, String requestId) {
        return scheduling.schedule(
                workOrders.require(workOrderNo), slotId, WorkOrderStore.Actor.ops(operatorId), requestId, true);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SlotView> slotsFor(String workOrderNo, LocalDate from, int days) {
        return workOrderViews.slotsFor(workOrders.require(workOrderNo), from, days);
    }

    @Override
    @Transactional
    public WorkOrderView recordOnBehalf(String workOrderNo, ProviderStatusUpdate u, long operatorId) {
        ServiceWorkOrderRow r = workOrders.require(workOrderNo);
        WorkOrderStore.Actor actor = WorkOrderStore.Actor.ops(operatorId);
        String status = u.status() == null ? "" : u.status();
        switch (status) {
            case "STARTED" -> execution.start(r, u.technicianId(), actor, u.requestId());
            case "COMPLETED" -> {
                if (u.fileKeys() == null || u.fileKeys().isEmpty()) {
                    throw new BizException(FulfillmentError.FUL_PROOF_REQUIRED);
                }
                if (!workOrders.replayed(r.workOrderNo, u.requestId())) {
                    u.fileKeys()
                            .forEach(f -> execution.addProof(r, new ProofCommand("AFTER_PHOTO", f, null, null), actor));
                    if (u.serialNo() != null && !u.serialNo().isBlank()) {
                        execution.addProof(r, new ProofCommand("SERIAL_NO", null, u.serialNo(), null), actor);
                    }
                }
                // 运营代录：凭证来自服务方线下回传，只要求完工照片，不要求签名（设计“没有对接能力的由运营代录”）
                execution.complete(r, actor, u.requestId(), false);
            }
            case "TECHNICIAN_NO_SHOW" -> dispatch.reassign(r, "TECHNICIAN_NO_SHOW", actor);
            case "BUYER_NO_SHOW", "SITE_NOT_READY", "PRODUCT_DAMAGED" ->
                applyException(r, status, u.fileKeys(), u.remark(), u.requestId(), actor);
            case "FAILED" -> applyException(r, "OTHER", u.fileKeys(), u.remark(), u.requestId(), actor);
            default -> throw new BizException(FulfillmentError.FUL_WORK_ORDER_STATE);
        }
        return workOrderViews.view(r);
    }

    /** 运营代录提货：服务方取送装工单上的服务方（未派的不能提货）。 */
    @Override
    @Transactional
    public void confirmPickup(String deliveryNo, long operatorId) {
        ServiceWorkOrderRow r = workOrders.orders.selectOne(new QueryWrapper<ServiceWorkOrderRow>()
                .eq("delivery_no", deliveryNo)
                .isNotNull("provider_id")
                .last("LIMIT 1"));
        if (r == null) {
            throw new BizException(FulfillmentError.FUL_WORK_ORDER_STATE);
        }
        providerDelivery.providerPickup(deliveryNo, r.providerId);
    }

    @Override
    @Transactional(readOnly = true)
    public long todoUnassigned() {
        return workOrders.orders.selectCount(new QueryWrapper<ServiceWorkOrderRow>()
                .eq("status", WorkOrderStatus.SCHEDULED.name())
                .isNull("combined_with"));
    }

    // ================================================================ 定时任务（ServiceJobs 调用；逐条隔离，每条一个事务）

    /** 对象存储调用不开事务（{@link ServiceProofPurge}）。 */
    void purgeExpiredProofs() {
        purge.purgeExpired();
    }

    List<String> dueHolds(int limit) {
        return slots.due(limit).stream().map(h -> h.holdNo).toList();
    }

    @Transactional
    public void expireHold(String holdNo) {
        var h = slots.holds.selectOne(
                new QueryWrapper<com.yuanyuan.fulfillment.infrastructure.SlotHoldRow>().eq("hold_no", holdNo));
        if (h != null && h.expiresAt != null && !h.expiresAt.isAfter(s.nowLdt())) {
            slots.release(h, ServiceSlots.EXPIRED);
        }
    }

    /** 重试自动派单：SCHEDULED、未暂停、有服务方。 */
    List<String> dueDispatch(int limit) {
        return workOrders
                .orders
                .selectList(new QueryWrapper<ServiceWorkOrderRow>()
                        .eq("status", WorkOrderStatus.SCHEDULED.name())
                        .isNull("hold_biz_no")
                        .isNull("combined_with")
                        .isNotNull("provider_id")
                        .last("LIMIT " + limit))
                .stream()
                .map(r -> r.workOrderNo)
                .toList();
    }

    @Transactional
    public void dispatchOne(String no) {
        dispatch.tryDispatch(workOrders.require(no), WorkOrderStore.Actor.SYSTEM);
    }

    /** 到期的待预约提醒：下一个提醒点 + 7 天；60 天到期的工单由 {@link #dueExpire} 取消。 */
    List<String> dueReminders(int limit) {
        return workOrders
                .orders
                .selectList(new QueryWrapper<ServiceWorkOrderRow>()
                        .eq("status", WorkOrderStatus.PENDING_SCHEDULE.name())
                        .isNull("hold_biz_no")
                        .le("schedule_due_at", s.nowLdt())
                        .last("LIMIT " + limit))
                .stream()
                .map(r -> r.workOrderNo)
                .toList();
    }

    @Transactional
    public void remindOne(String no) {
        ServiceWorkOrderRow r = workOrders.require(no);
        if (WorkOrderStore.status(r) != WorkOrderStatus.PENDING_SCHEDULE) {
            return;
        }
        Instant now = s.now();
        int updated = workOrders.orders.update(
                null,
                new UpdateWrapper<ServiceWorkOrderRow>()
                        .set("schedule_due_at", FulfillmentStore.ldt(now.plus(Duration.ofDays(7))))
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("id", r.id)
                        .eq("version", r.version));
        if (updated == 1) {
            int days = (int) ChronoUnit.DAYS.between(
                    FulfillmentStore.instant(r.goodsDeliveredAt != null ? r.goodsDeliveredAt : r.createdAt), now);
            s.publish(new WorkOrderScheduleOverdue(
                    DomainEvent.newEventId(),
                    r.workOrderNo,
                    now,
                    r.orderNo,
                    r.buyerId,
                    days,
                    false,
                    workOrders.feePaid(r),
                    s.bizCodeOf(r.orderNo)));
        }
    }

    List<String> dueExpire(int limit) {
        return workOrders
                .orders
                .selectList(new QueryWrapper<ServiceWorkOrderRow>()
                        .eq("status", WorkOrderStatus.PENDING_SCHEDULE.name())
                        .le("expire_at", s.nowLdt())
                        .last("LIMIT " + limit))
                .stream()
                .map(r -> r.workOrderNo)
                .toList();
    }

    @Transactional
    public void expireOne(String no) {
        ServiceWorkOrderRow r = workOrders.require(no);
        if (WorkOrderStore.status(r) == WorkOrderStatus.PENDING_SCHEDULE) {
            execution.cancel(r, WorkOrderStore.CANCEL_SCHEDULE_EXPIRED, WorkOrderStore.Actor.SYSTEM);
        }
    }

    /** 上门前一天提醒：时段开始在 24 小时内、未开工、未提醒。 */
    List<String> dueVisitReminders(int limit) {
        Instant now = s.now();
        return workOrders
                .orders
                .selectList(new QueryWrapper<ServiceWorkOrderRow>()
                        .in("status", WorkOrderStatus.SCHEDULED.name(), WorkOrderStatus.DISPATCHED.name())
                        .isNull("visit_reminded_at")
                        .isNull("combined_with")
                        .isNull("hold_biz_no")
                        .gt("window_start", FulfillmentStore.ldt(now))
                        .le("window_start", FulfillmentStore.ldt(now.plus(Duration.ofHours(24))))
                        .last("LIMIT " + limit))
                .stream()
                .map(r -> r.workOrderNo)
                .toList();
    }

    @Transactional
    public void visitRemindOne(String no) {
        ServiceWorkOrderRow r = workOrders.require(no);
        int updated = workOrders.orders.update(
                null,
                new UpdateWrapper<ServiceWorkOrderRow>()
                        .set("visit_reminded_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("id", r.id)
                        .isNull("visit_reminded_at"));
        if (updated == 1) {
            s.publish(new WorkOrderVisitUpcoming(
                    DomainEvent.newEventId(),
                    r.workOrderNo,
                    s.now(),
                    r.orderNo,
                    r.buyerId,
                    r.scheduledDate,
                    r.windowCode,
                    r.timeZone,
                    s.bizCodeOf(r.orderNo)));
        }
    }

    /**
     * 资质扫描（任务入口，不开事务）：30 天内到期 → EXPIRING + 提醒；已过期 → EXPIRED，基础资质过期的服务方停派。
     * 按 id 游标分批取，每条资质（含它引起的停派）单独一个事务；单条失败只记日志、游标照常前进（变更 iteration-5 #850）。
     */
    public void scanLicenses() {
        LocalDate today = slots.today();
        eachLicense(
                () -> new QueryWrapper<ProviderLicenseRow>()
                        .eq("status", ServiceSlots.VALID)
                        .le("valid_to", today.plusDays(30))
                        .ge("valid_to", today),
                id -> markExpiring(id, today));
        eachLicense(
                () -> new QueryWrapper<ProviderLicenseRow>()
                        .in("status", ServiceSlots.VALID, ServiceSlots.EXPIRING)
                        .lt("valid_to", today),
                id -> markExpired(id, today));
    }

    static final int LICENSE_BATCH = 500;

    private void eachLicense(
            java.util.function.Supplier<QueryWrapper<ProviderLicenseRow>> due, java.util.function.LongConsumer action) {
        long cursor = 0;
        List<Long> ids;
        do {
            ids = slots
                    .licenses
                    .selectList(due.get()
                            .select("id")
                            .gt("id", cursor)
                            .orderByAsc("id")
                            .last("LIMIT " + LICENSE_BATCH))
                    .stream()
                    .map(l -> l.id)
                    .toList();
            FulfillmentStore.eachIsolated(
                    ServiceJobs.LICENSE, ids, String::valueOf, id -> tx.executeWithoutResult(t -> action.accept(id)));
            if (!ids.isEmpty()) {
                cursor = ids.getLast();
            }
        } while (ids.size() == LICENSE_BATCH);
    }

    /** 单条转 EXPIRING：条件更新（仍是 VALID）成功才发提醒，重放不重复。 */
    void markExpiring(long id, LocalDate today) {
        ProviderLicenseRow l = slots.licenses.selectById(id);
        if (l == null
                || !ServiceSlots.VALID.equals(l.status)
                || l.validTo.isBefore(today)
                || l.validTo.isAfter(today.plusDays(30))
                || !moveLicense(l, ServiceSlots.EXPIRING)) {
            return;
        }
        s.publish(new ProviderLicenseExpiring(
                DomainEvent.newEventId(),
                String.valueOf(l.id),
                s.now(),
                l.providerId,
                l.technicianId,
                l.licenseType,
                l.validTo,
                FulfillmentStore.NO_BIZ_CODE));
    }

    /** 单条转 EXPIRED；基础资质不再齐全的在用服务方在同一事务内停派。 */
    void markExpired(long id, LocalDate today) {
        ProviderLicenseRow l = slots.licenses.selectById(id);
        if (l == null
                || !(ServiceSlots.VALID.equals(l.status) || ServiceSlots.EXPIRING.equals(l.status))
                || !l.validTo.isBefore(today)
                || !moveLicense(l, "EXPIRED")) {
            return;
        }
        ServiceProviderRow p = slots.providers.selectById(l.providerId);
        if (p != null && ServiceSlots.ACTIVE.equals(p.status) && !slots.licensesValid(p.id, null, Set.of())) {
            suspendInternal(p, "LICENSE_EXPIRED");
        }
    }

    /** 按读到的状态条件更新，影响 0 行（已被并发改走）返回 false。 */
    private boolean moveLicense(ProviderLicenseRow l, String to) {
        return slots.licenses.update(
                        null,
                        new UpdateWrapper<ProviderLicenseRow>()
                                .set("status", to)
                                .set("updated_at", s.nowLdt())
                                .setSql("version = version + 1")
                                .eq("id", l.id)
                                .eq("status", l.status))
                == 1;
    }
}
