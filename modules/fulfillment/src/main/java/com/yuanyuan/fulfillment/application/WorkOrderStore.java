package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.fulfillment.domain.WorkOrderRules;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentItemMapper;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentItemRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceCapacitySlotRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceTechnicianMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderLogMapper;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderLogRow;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderProofMapper;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 服务工单（履约“上门服务履约”）：工单的读写基础：查询、按 version 条件更新、日志与请求号去重、时段字段与预约时限。最底层，不依赖其他工单类。
 *
 * <p>写操作按 version 条件更新，影响 0 行即并发冲突（FUL_WORK_ORDER_STATE）；事务由调用方（{@link ServiceAppointmentService} 等）提供。
 */
@Component
class WorkOrderStore {

    /** 操作人。 */
    record Actor(String type, String id) {
        static final Actor SYSTEM = new Actor("SYSTEM", "system");

        static Actor ops(long id) {
            return new Actor("OPS", String.valueOf(id));
        }

        static Actor buyer(long id) {
            return new Actor("BUYER", String.valueOf(id));
        }

        static Actor technician(long id) {
            return new Actor("TECHNICIAN", String.valueOf(id));
        }
    }

    static final String CANCEL_SCHEDULE_EXPIRED = "SCHEDULE_EXPIRED";
    static final String CANCEL_COMBINED = "COMBINED_CANCELLED";
    static final String PROVIDER_DELIVERY = "PROVIDER_DELIVERY";

    final ServiceWorkOrderMapper orders;
    final WorkOrderLogMapper logs;
    final WorkOrderProofMapper proofs;
    final ServiceTechnicianMapper technicians;
    private final FulfillmentItemMapper items;
    private final ServiceSlots slots;
    private final SysConfig config;
    private final FulfillmentStore s;

    WorkOrderStore(
            ServiceWorkOrderMapper orders,
            WorkOrderLogMapper logs,
            WorkOrderProofMapper proofs,
            ServiceTechnicianMapper technicians,
            FulfillmentItemMapper items,
            ServiceSlots slots,
            SysConfig config,
            FulfillmentStore s) {
        this.orders = orders;
        this.logs = logs;
        this.proofs = proofs;
        this.technicians = technicians;
        this.items = items;
        this.slots = slots;
        this.config = config;
        this.s = s;
    }

    ServiceWorkOrderRow require(String workOrderNo) {
        ServiceWorkOrderRow r =
                orders.selectOne(new QueryWrapper<ServiceWorkOrderRow>().eq("work_order_no", workOrderNo));
        if (r == null) {
            throw new BizException(FulfillmentError.FUL_WORK_ORDER_NOT_FOUND);
        }
        return r;
    }

    List<ServiceWorkOrderRow> ofOrder(String orderNo) {
        return orders.selectList(
                new QueryWrapper<ServiceWorkOrderRow>().eq("order_no", orderNo).orderByAsc("id"));
    }

    List<ServiceWorkOrderRow> companions(String workOrderNo) {
        return orders.selectList(new QueryWrapper<ServiceWorkOrderRow>().eq("combined_with", workOrderNo));
    }

    static WorkOrderStatus status(ServiceWorkOrderRow r) {
        return WorkOrderStatus.valueOf(r.status);
    }

    static WorkOrderRules.Facts facts(ServiceWorkOrderRow r) {
        return new WorkOrderRules.Facts(
                status(r),
                ServiceType.valueOf(r.serviceType),
                r.combinedWith != null,
                r.holdBizNo != null,
                r.goodsDeliveredAt != null,
                FulfillmentStore.instant(r.windowStart));
    }

    static Set<String> licenses(ServiceWorkOrderRow r) {
        return r.requiredLicenses == null
                ? Set.of()
                : new LinkedHashSet<>(Arrays.asList(r.requiredLicenses.split(",")));
    }

    /** 服务行有实付（INCLUDED 单价 0 时没有钱可退，邮件不说退费；变更 iteration-5 #336）。查不到行时按已付，与旧文案一致。 */
    Boolean feePaid(ServiceWorkOrderRow r) {
        FulfillmentItemRow i = items.selectOne(new QueryWrapper<FulfillmentItemRow>()
                .eq("fulfillment_no", r.fulfillmentNo)
                .eq("item_id", r.itemId)
                .last("LIMIT 1"));
        return i == null || i.payAmount == null || i.payAmount.signum() > 0;
    }

    /** 按 version 写回全部可变字段；影响 0 行即冲突。 */
    void save(ServiceWorkOrderRow r) {
        int expected = r.version;
        r.version = expected + 1;
        r.updatedAt = s.nowLdt();
        int n = orders.update(
                r,
                new UpdateWrapper<ServiceWorkOrderRow>()
                        .eq("id", r.id)
                        .eq("version", expected)
                        // MyBatis-Plus 默认不写 null，可清空的字段显式置空
                        .set(r.providerId == null, "provider_id", null)
                        .set(r.technicianId == null, "technician_id", null)
                        .set(r.slotId == null, "slot_id", null)
                        .set(r.holdNo == null, "hold_no", null)
                        .set(r.scheduledDate == null, "scheduled_date", null)
                        .set(r.windowCode == null, "window_code", null)
                        .set(r.windowStart == null, "window_start", null)
                        .set(r.windowEnd == null, "window_end", null)
                        .set(r.holdBizNo == null, "hold_biz_no", null)
                        .set(r.scheduleDueAt == null, "schedule_due_at", null)
                        .set(r.expireAt == null, "expire_at", null)
                        .set(r.visitRemindedAt == null, "visit_reminded_at", null));
        if (n == 0) {
            r.version = expected;
            throw new BizException(FulfillmentError.FUL_WORK_ORDER_STATE);
        }
    }

    void log(ServiceWorkOrderRow r, String from, String action, Actor actor, String requestId, String remark) {
        WorkOrderLogRow l = new WorkOrderLogRow();
        l.id = s.ids.nextId();
        l.workOrderNo = r.workOrderNo;
        l.fromStatus = from;
        l.toStatus = r.status;
        l.action = action;
        l.operatorType = actor.type();
        l.operatorId = actor.id();
        l.requestId = requestId;
        l.remark = FulfillmentStore.truncate(remark, 512);
        l.createdAt = s.nowLdt();
        logs.insert(l);
    }

    /** 同一工单同一请求号已处理过（重复提交直接返回上次结果）。 */
    boolean replayed(String workOrderNo, String requestId) {
        return requestId != null
                && !requestId.isBlank()
                && logs.selectCount(new QueryWrapper<WorkOrderLogRow>()
                                .eq("work_order_no", workOrderNo)
                                .eq("request_id", requestId))
                        > 0;
    }

    static BizException stateError() {
        return new BizException(FulfillmentError.FUL_WORK_ORDER_STATE);
    }

    void releaseBooked(ServiceWorkOrderRow r) {
        if (r.slotId != null) {
            slots.slots.releaseBooked(r.slotId);
        }
    }

    void clearSlot(ServiceWorkOrderRow r) {
        r.slotId = null;
        r.holdNo = null;
        r.scheduledDate = null;
        r.windowCode = null;
        r.windowStart = null;
        r.windowEnd = null;
    }

    /** 工单的日期与时间窗口跟随时段：各服务方同一窗口代码的起止时间、时区可以不同（换服务方时不能还显示原来的时间，变更 iteration-5 #287）。 */
    void applyWindow(ServiceWorkOrderRow r, ServiceCapacitySlotRow slot) {
        String tz = slots.timeZone(slot.providerId, r.serviceType);
        ZoneId zone = ZoneId.of(tz);
        r.scheduledDate = slot.serviceDate;
        r.windowCode = slot.windowCode;
        r.windowStart = FulfillmentStore.ldt(
                slot.serviceDate.atTime(slot.windowStart).atZone(zone).toInstant());
        r.windowEnd = FulfillmentStore.ldt(
                slot.serviceDate.atTime(slot.windowEnd).atZone(zone).toInstant());
        r.timeZone = tz;
    }

    void resetScheduleClock(ServiceWorkOrderRow r, Instant from) {
        r.scheduleDueAt = FulfillmentStore.ldt(from.plus(remindAfter()));
        r.expireAt = FulfillmentStore.ldt(from.plus(expireAfter()));
    }

    Duration remindAfter() {
        return config.getDuration("fulfillment.service.schedule-remind-after", Duration.ofDays(14));
    }

    Duration expireAfter() {
        return config.getDuration("fulfillment.service.schedule-expire-after", Duration.ofDays(60));
    }
}
