package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.fulfillment.ProviderLicenseExpiring;
import com.yuanyuan.events.fulfillment.WorkOrderScheduleOverdue;
import com.yuanyuan.events.fulfillment.WorkOrderVisitUpcoming;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.fulfillment.infrastructure.ProviderLicenseRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceProviderRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** 上门服务定时任务的步骤（{@link ServiceJobs} 调用；逐条隔离，每条一个事务）。 */
@Service
class ServiceJobSteps {

    private final WorkOrderStore workOrders;
    private final WorkOrderDispatch dispatch;
    private final WorkOrderExecution execution;
    private final ServiceProviderSuspension suspension;
    private final ServiceSlots slots;
    private final FulfillmentStore s;
    private final ServiceProofPurge purge;
    private final TransactionTemplate tx;

    ServiceJobSteps(
            WorkOrderStore workOrders,
            WorkOrderDispatch dispatch,
            WorkOrderExecution execution,
            ServiceProviderSuspension suspension,
            ServiceSlots slots,
            FulfillmentStore s,
            ServiceProofPurge purge,
            TransactionTemplate tx) {
        this.workOrders = workOrders;
        this.dispatch = dispatch;
        this.execution = execution;
        this.suspension = suspension;
        this.slots = slots;
        this.s = s;
        this.purge = purge;
        this.tx = tx;
    }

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
            suspension.suspendInternal(p, "LICENSE_EXPIRED");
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
