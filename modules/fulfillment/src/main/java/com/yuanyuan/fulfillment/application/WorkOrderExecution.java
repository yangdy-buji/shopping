package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.events.fulfillment.WorkOrderCancelled;
import com.yuanyuan.events.fulfillment.WorkOrderCompleted;
import com.yuanyuan.events.fulfillment.WorkOrderCreated;
import com.yuanyuan.events.fulfillment.WorkOrderFailed;
import com.yuanyuan.events.fulfillment.WorkOrderNoShow;
import com.yuanyuan.events.fulfillment.WorkOrderStarted;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.ServiceWorkOrderOpsApi.ProofCommand;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.fulfillment.application.WorkOrderStore.Actor;
import com.yuanyuan.fulfillment.domain.FulfillmentOrderStatus;
import com.yuanyuan.fulfillment.domain.WorkOrderRules;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderProofRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 服务工单（履约“上门服务履约”）：上门执行与终结：开工、凭证、完工、爽约、失败、取消、暂停、减件与返工。终结后的发货单处理见 {@link WorkOrderDelivery}。
 *
 * <p>写操作按 version 条件更新，影响 0 行即并发冲突（FUL_WORK_ORDER_STATE）；事务由调用方（{@link ServiceAppointmentService} 等）提供。
 */
@Component
class WorkOrderExecution {

    private final WorkOrderStore store;
    private final WorkOrderViews views;
    private final WorkOrderDispatch dispatch;
    private final WorkOrderDelivery delivery;
    private final ServiceProofFiles files;
    private final FulfillmentStore s;

    WorkOrderExecution(
            WorkOrderStore store,
            WorkOrderViews views,
            WorkOrderDispatch dispatch,
            WorkOrderDelivery delivery,
            ServiceProofFiles files,
            FulfillmentStore s) {
        this.store = store;
        this.views = views;
        this.dispatch = dispatch;
        this.delivery = delivery;
        this.files = files;
        this.s = s;
    }

    void start(ServiceWorkOrderRow r, Long technicianId, Actor actor, String requestId) {
        if (store.replayed(r.workOrderNo, requestId) || WorkOrderStore.status(r) == WorkOrderStatus.IN_PROGRESS) {
            return;
        }
        if (WorkOrderStore.status(r) != WorkOrderStatus.DISPATCHED || r.holdBizNo != null) {
            throw WorkOrderStore.stateError();
        }
        Instant now = s.now();
        String from = r.status;
        r.status = WorkOrderStatus.IN_PROGRESS.name();
        r.startedAt = FulfillmentStore.ldt(now);
        if (technicianId != null) {
            r.technicianId = technicianId;
        }
        store.save(r);
        store.log(r, from, "START", actor, requestId, null);
        for (ServiceWorkOrderRow c : store.companions(r.workOrderNo)) {
            if (WorkOrderStore.status(c) == WorkOrderStatus.DISPATCHED) {
                start(c, technicianId, actor, null);
            }
        }
        s.publish(new WorkOrderStarted(
                DomainEvent.newEventId(),
                r.workOrderNo,
                now,
                r.orderNo,
                r.itemId,
                r.serviceType,
                now,
                s.bizCodeOf(r.orderNo)));
    }

    void addProof(ServiceWorkOrderRow r, ProofCommand cmd, Actor actor) {
        if (cmd.fileKey() != null) {
            files.requireIssued(r.workOrderNo, cmd.fileKey());
        }
        WorkOrderProofRow p = new WorkOrderProofRow();
        p.id = s.ids.nextId();
        p.workOrderNo = r.workOrderNo;
        p.proofType = cmd.proofType();
        p.fileKey = cmd.fileKey();
        p.content = FulfillmentStore.truncate(cmd.content(), 256);
        p.geoLat = cmd.at() == null ? null : cmd.at().lat();
        p.geoLng = cmd.at() == null ? null : cmd.at().lng();
        p.operatorType = actor.type();
        p.operatorId = actor.id();
        p.createdAt = s.nowLdt();
        store.proofs.insert(p);
    }

    /** IN_PROGRESS → COMPLETED。送装一体：未登记提货的先补提货，完工视为发货单签收。 */
    void complete(ServiceWorkOrderRow r, Actor actor, String requestId, boolean checkProofs) {
        if (store.replayed(r.workOrderNo, requestId) || WorkOrderStore.status(r) == WorkOrderStatus.COMPLETED) {
            return;
        }
        if (WorkOrderStore.status(r) != WorkOrderStatus.IN_PROGRESS) {
            throw WorkOrderStore.stateError();
        }
        if (checkProofs
                && !WorkOrderRules.proofComplete(views.proofsOf(r.workOrderNo).stream()
                        .map(p -> p.proofType)
                        .toList())) {
            throw new BizException(FulfillmentError.FUL_PROOF_REQUIRED);
        }
        Instant now = s.now();
        String from = r.status;
        r.status = WorkOrderStatus.COMPLETED.name();
        r.completedAt = FulfillmentStore.ldt(now);
        store.save(r);
        store.log(r, from, "COMPLETE", actor, requestId, null);
        s.publish(new WorkOrderCompleted(
                DomainEvent.newEventId(),
                r.workOrderNo,
                now,
                r.orderNo,
                r.buyerId,
                r.itemId,
                r.parentItemId,
                r.serviceType,
                now,
                r.redoOf,
                s.bizCodeOf(r.orderNo)));
        for (ServiceWorkOrderRow c : store.companions(r.workOrderNo)) {
            if (WorkOrderStore.status(c) == WorkOrderStatus.IN_PROGRESS) {
                complete(c, actor, null, false);
            }
        }
        delivery.afterVisitEnded(r, now);
        closeServiceFulfillment(r);
    }

    /** 买家爽约：第一次回到待预约（释放时段），第二次 FAILED。 */
    void noShow(ServiceWorkOrderRow r, Actor actor, String requestId) {
        if (store.replayed(r.workOrderNo, requestId)) {
            return;
        }
        WorkOrderStatus st = WorkOrderStore.status(r);
        if (st != WorkOrderStatus.SCHEDULED && st != WorkOrderStatus.DISPATCHED && st != WorkOrderStatus.IN_PROGRESS) {
            throw WorkOrderStore.stateError();
        }
        int count = r.noShowCount + 1;
        if (WorkOrderRules.afterNoShow(count) == WorkOrderStatus.FAILED) {
            r.noShowCount = count;
            fail(r, "BUYER_NO_SHOW", actor, requestId, "Second buyer no-show");
            return;
        }
        String from = r.status;
        r.noShowCount = count;
        store.releaseBooked(r);
        store.clearSlot(r);
        r.status = WorkOrderStatus.PENDING_SCHEDULE.name();
        r.technicianId = null;
        r.startedAt = null;
        if (ServiceType.valueOf(r.serviceType).deliveredByProvider() || r.goodsDeliveredAt != null) {
            store.resetScheduleClock(r, s.now());
        }
        store.save(r);
        store.log(r, from, "NO_SHOW", actor, requestId, null);
        for (ServiceWorkOrderRow c : store.companions(r.workOrderNo)) {
            if (!WorkOrderStore.status(c).terminal()) {
                String cf = c.status;
                store.clearSlot(c);
                c.status = WorkOrderStatus.PENDING_SCHEDULE.name();
                c.technicianId = null;
                c.startedAt = null;
                store.save(c);
                store.log(c, cf, "NO_SHOW", actor, null, "Combined with " + r.workOrderNo);
            }
        }
        s.publish(new WorkOrderNoShow(
                DomainEvent.newEventId(), r.workOrderNo, s.now(), r.orderNo, r.buyerId, count, s.bizCodeOf(r.orderNo)));
    }

    /** FAILED 终态：释放未到的时段；售后消费 WorkOrderFailed 退服务费。从属工单一并失败。 */
    void fail(ServiceWorkOrderRow r, String reason, Actor actor, String requestId, String remark) {
        if (store.replayed(r.workOrderNo, requestId) || WorkOrderStore.status(r).terminal()) {
            return;
        }
        Instant now = s.now();
        String from = r.status;
        boolean future =
                r.windowStart != null && FulfillmentStore.instant(r.windowStart).isAfter(now);
        if (future) {
            store.releaseBooked(r);
        }
        r.status = WorkOrderStatus.FAILED.name();
        r.failReason = reason;
        store.save(r);
        store.log(r, from, "FAIL", actor, requestId, remark == null ? reason : reason + ": " + remark);
        s.publish(new WorkOrderFailed(
                DomainEvent.newEventId(),
                r.workOrderNo,
                now,
                r.orderNo,
                r.buyerId,
                r.itemId,
                r.parentItemId,
                reason,
                r.redoOf,
                store.feePaid(r),
                s.bizCodeOf(r.orderNo)));
        for (ServiceWorkOrderRow c : store.companions(r.workOrderNo)) {
            fail(c, reason, actor, null, "Combined with " + r.workOrderNo);
        }
        delivery.afterVisitEnded(r, now);
        closeServiceFulfillment(r);
    }

    /** 取消未开工工单并释放时段；已开工或已终结返回 false。 */
    boolean cancel(ServiceWorkOrderRow r, String reason, Actor actor) {
        if (WorkOrderStore.status(r) == WorkOrderStatus.CANCELLED) {
            return true;
        }
        if (!WorkOrderStore.status(r).cancellable()) {
            return false;
        }
        Instant now = s.now();
        String from = r.status;
        store.releaseBooked(r);
        r.status = WorkOrderStatus.CANCELLED.name();
        r.cancelReason = reason;
        r.holdBizNo = null;
        r.scheduleDueAt = null;
        r.expireAt = null;
        store.save(r);
        store.log(r, from, "CANCEL", actor, null, reason);
        s.publish(new WorkOrderCancelled(
                DomainEvent.newEventId(),
                r.workOrderNo,
                now,
                r.orderNo,
                r.buyerId,
                r.itemId,
                reason,
                r.redoOf,
                store.feePaid(r),
                s.bizCodeOf(r.orderNo)));
        for (ServiceWorkOrderRow c : store.companions(r.workOrderNo)) {
            cancel(c, WorkOrderStore.CANCEL_COMBINED, actor);
        }
        delivery.afterVisitEnded(r, now);
        closeServiceFulfillment(r);
        return true;
    }

    /**
     * 主商品只退部分件数：工单不取消，上门件数减到还要服务的数量（售后“增值服务”第 2 条；变更 iteration-5 #287）。
     * 按目标值写，只减不增，重放不变。
     */
    void reduceQuantity(ServiceWorkOrderRow r, BigDecimal quantity, String bizNo, Actor actor) {
        if (WorkOrderStore.status(r).terminal() || quantity.signum() <= 0 || quantity.compareTo(r.quantity) >= 0) {
            return;
        }
        r.quantity = quantity;
        store.save(r);
        store.log(r, r.status, "REDUCE_QUANTITY", actor, null, bizNo);
    }

    /** 全部工单终结后服务履约单 FULFILLED。 */
    private void closeServiceFulfillment(ServiceWorkOrderRow r) {
        boolean all = store
                .orders
                .selectList(new QueryWrapper<ServiceWorkOrderRow>().eq("fulfillment_no", r.fulfillmentNo))
                .stream()
                .allMatch(w -> WorkOrderStore.status(w).terminal());
        if (all) {
            s.orders.update(
                    null,
                    new UpdateWrapper<FulfillmentOrderRow>()
                            .set("status", FulfillmentOrderStatus.FULFILLED.name())
                            .set("fulfilled_at", s.nowLdt())
                            .set("updated_at", s.nowLdt())
                            .setSql("version = version + 1")
                            .eq("fulfillment_no", r.fulfillmentNo)
                            .eq("status", FulfillmentOrderStatus.IN_PROGRESS.name()));
        }
    }

    void hold(ServiceWorkOrderRow r, String bizNo, Actor actor) {
        if (WorkOrderStore.status(r).terminal() || bizNo.equals(r.holdBizNo)) {
            return;
        }
        if (r.holdBizNo != null) {
            throw WorkOrderStore.stateError();
        }
        r.holdBizNo = bizNo;
        store.save(r);
        store.log(r, r.status, "HOLD", actor, null, bizNo);
    }

    void releaseHold(ServiceWorkOrderRow r, String bizNo, Actor actor) {
        if (!bizNo.equals(r.holdBizNo)) {
            return;
        }
        r.holdBizNo = null;
        store.save(r);
        store.log(r, r.status, "RELEASE_HOLD", actor, null, bizNo);
        dispatch.tryDispatch(r, Actor.SYSTEM);
    }

    /** 质量返工：原单须已完成；新工单待预约（下一 seq），保留原服务方优先，不再收费。幂等键 bizNo + 原工单。 */
    ServiceWorkOrderRow redo(ServiceWorkOrderRow r, String bizNo, String remark, Actor actor) {
        if (WorkOrderStore.status(r) != WorkOrderStatus.COMPLETED) {
            throw WorkOrderStore.stateError();
        }
        String request = "REDO:" + bizNo;
        List<ServiceWorkOrderRow> same = store.orders.selectList(new QueryWrapper<ServiceWorkOrderRow>()
                .eq("order_no", r.orderNo)
                .eq("item_id", r.itemId));
        for (ServiceWorkOrderRow x : same) {
            if (r.workOrderNo.equals(x.redoOf) && store.replayed(x.workOrderNo, request)) {
                return x;
            }
        }
        Instant now = s.now();
        ServiceWorkOrderRow n = new ServiceWorkOrderRow();
        n.id = s.ids.nextId();
        n.workOrderNo = "WO" + n.id;
        n.fulfillmentNo = r.fulfillmentNo;
        n.orderNo = r.orderNo;
        n.itemId = r.itemId;
        n.parentItemId = r.parentItemId;
        n.sellerId = r.sellerId;
        n.buyerId = r.buyerId;
        n.serviceOfferId = r.serviceOfferId;
        n.serviceProductId = r.serviceProductId;
        n.serviceType = r.serviceType;
        n.title = r.title;
        n.quantity = r.quantity;
        n.requiredLicenses = r.requiredLicenses;
        n.addressSnapshot = r.addressSnapshot;
        n.serviceZip = r.serviceZip;
        n.serviceState = r.serviceState;
        n.status = WorkOrderStatus.PENDING_SCHEDULE.name();
        n.rescheduleCount = 0;
        n.noShowCount = 0;
        n.reassignCount = 0;
        n.redoOf = r.workOrderNo;
        n.seq = same.stream().mapToInt(x -> x.seq).max().orElse(0) + 1;
        n.goodsDeliveredAt = FulfillmentStore.ldt(now);
        store.resetScheduleClock(n, now);
        n.version = 0;
        n.createdAt = FulfillmentStore.ldt(now);
        n.updatedAt = n.createdAt;
        store.orders.insert(n);
        store.log(n, null, "REDO", actor, request, remark);
        s.orders.update(
                null,
                new UpdateWrapper<FulfillmentOrderRow>()
                        .set("status", FulfillmentOrderStatus.IN_PROGRESS.name())
                        .set("updated_at", s.nowLdt())
                        .setSql("version = version + 1")
                        .eq("fulfillment_no", r.fulfillmentNo)
                        // 只把已完结的服务履约单重新打开（已是 IN_PROGRESS 不用改；变更 iteration-5 #852）
                        .eq("status", FulfillmentOrderStatus.FULFILLED.name()));
        s.publish(new WorkOrderCreated(
                DomainEvent.newEventId(),
                n.workOrderNo,
                now,
                n.orderNo,
                n.itemId,
                n.parentItemId,
                n.serviceType,
                n.status,
                r.workOrderNo,
                s.bizCodeOf(n.orderNo)));
        return n;
    }
}
