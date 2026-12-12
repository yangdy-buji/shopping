package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.SlotView;
import com.yuanyuan.fulfillment.api.ServiceAppointmentApi.WorkOrderView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.CapacityCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.CapacitySlotView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.CreateProviderCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.LicenseCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.LicenseView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofUploadView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProviderDetailView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProviderStatusUpdate;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProviderView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ServiceAreaCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ServiceProviderAdminApi;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.TechnicianCommand;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.TechnicianView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WindowCapacity;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderDetailView;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderQuery;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.WorkOrderRowView;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.fulfillment.infrastructure.ProviderLicenseRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceAreaRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceCapacitySlotRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceProviderRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceTechnicianRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 运营后台上门服务接口：服务方与资质、技师、服务区域与产能、派单与代录。 */
@Service
class ServiceProviderAdminService implements ServiceProviderAdminApi {

    private static final Set<String> PROVIDER_TYPES = Set.of("SELF", "THIRD_PARTY");
    private static final Set<String> MODES = Set.of("APP", "MANUAL");

    private final WorkOrderStore workOrders;
    private final WorkOrderViews workOrderViews;
    private final WorkOrderDispatch dispatch;
    private final WorkOrderScheduling scheduling;
    private final WorkOrderExecution execution;
    private final WorkOrderDelivery providerDelivery;
    private final WorkOrderFieldSupport support;
    private final ServiceProviderSuspension suspension;
    private final ServiceSlots slots;
    private final FulfillmentStore s;
    private final SecretCipher cipher;

    ServiceProviderAdminService(
            WorkOrderStore workOrders,
            WorkOrderViews workOrderViews,
            WorkOrderDispatch dispatch,
            WorkOrderScheduling scheduling,
            WorkOrderExecution execution,
            WorkOrderDelivery providerDelivery,
            WorkOrderFieldSupport support,
            ServiceProviderSuspension suspension,
            ServiceSlots slots,
            FulfillmentStore s,
            SecretCipher cipher) {
        this.workOrders = workOrders;
        this.workOrderViews = workOrderViews;
        this.dispatch = dispatch;
        this.scheduling = scheduling;
        this.execution = execution;
        this.providerDelivery = providerDelivery;
        this.support = support;
        this.suspension = suspension;
        this.slots = slots;
        this.s = s;
        this.cipher = cipher;
    }

    @Override
    @Transactional(readOnly = true)
    public ProofUploadView presignProof(String workOrderNo, ProofUploadCommand cmd) {
        return support.presignFor(workOrders.require(workOrderNo), cmd);
    }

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
                .map(ServiceProviderAdminService::view)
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

    /**
     * 批量设置服务商的时段容量（最长 180 天；weekdays 为空表示每天）：对区间内每一天的每个时段，没有就新建（开放），已有的改时段起止，
     * 容量不低于已占用与已预约之和。返回写入的时段数。
     */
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
        return suspension.suspendInternal(provider(providerId), reason == null || reason.isBlank() ? "MANUAL" : reason);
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
        return support.detail(r, WorkOrderStore.status(r) != WorkOrderStatus.PENDING_SCHEDULE);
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
                support.applyException(r, status, u.fileKeys(), u.remark(), u.requestId(), actor);
            case "FAILED" -> support.applyException(r, "OTHER", u.fileKeys(), u.remark(), u.requestId(), actor);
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
}
