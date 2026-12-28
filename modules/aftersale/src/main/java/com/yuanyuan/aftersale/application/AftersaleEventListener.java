package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.GiftHandling;
import com.yuanyuan.aftersale.api.GiftResult;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.api.SystemTrigger;
import com.yuanyuan.aftersale.application.AftersaleFlow.CreateSpec;
import com.yuanyuan.aftersale.application.AftersaleFlow.LineSpec;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.InterceptFlow.InterceptOutcome;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.AftersaleActionPolicy;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.BuyerRisk;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.CsCaseInternalApi;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.events.aftersale.AftersaleChoiceRequired;
import com.yuanyuan.events.fulfillment.InterceptResult;
import com.yuanyuan.events.fulfillment.LineQuantity;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.fulfillment.PackageLost;
import com.yuanyuan.events.fulfillment.PackageRecovered;
import com.yuanyuan.events.fulfillment.PackageReturnedToSender;
import com.yuanyuan.events.fulfillment.PickupRefundRequired;
import com.yuanyuan.events.fulfillment.ReshipDeliveryShipped;
import com.yuanyuan.events.fulfillment.ReturnShipmentException;
import com.yuanyuan.events.fulfillment.ReturnShipmentScanned;
import com.yuanyuan.events.fulfillment.ReturnShipmentSigned;
import com.yuanyuan.events.fulfillment.ReturnToSenderReceived;
import com.yuanyuan.events.fulfillment.ShipmentCancelRequired;
import com.yuanyuan.events.fulfillment.ShipmentDelayed;
import com.yuanyuan.events.fulfillment.ShipmentPickedUp;
import com.yuanyuan.events.fulfillment.TrackingNotActivated;
import com.yuanyuan.events.fulfillment.VoucherExpired;
import com.yuanyuan.events.fulfillment.WorkOrderCancelled;
import com.yuanyuan.events.fulfillment.WorkOrderFailed;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.payment.RefundFailed;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.trade.OrderCancelRequested;
import com.yuanyuan.events.trade.OrderRecallRefundRequired;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.trade.api.CancelRequestReason;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 订阅的事件（设计“订阅的事件（来源）”）：支付退款结果、履约拦截 / 退货轨迹 / 丢件 / 退回发件人 / 发货超期 / 补发出库、交易付款后取消与召回。
 * 监听器自带新事务，按 eventId 去重（ConsumedEventGuard）；与本模块无关的事件（如非售后退款）直接返回。
 * 业务上不成立的系统建单（订单不存在、已无可退）记录错误后结束，不重试。
 */
@Component
class AftersaleEventListener {

    private static final Logger log = LoggerFactory.getLogger(AftersaleEventListener.class);
    static final String PICKUP_CASE_SOURCE = "PICKUP_REFUND";
    static final String VOUCHER_EXPIRY_CASE_SOURCE = "VOUCHER_EXPIRY_REFUND";

    private final ConsumedEventGuard guard;
    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final AftersaleFlow flow;
    private final AftersaleApplications apps;
    private final OrderFactsService facts;
    private final ReasonCatalog reasons;
    private final RecallClaims recalls;
    private final CsCaseInternalApi cs;

    AftersaleEventListener(
            ConsumedEventGuard guard,
            AftersaleSupport s,
            AftersaleStore store,
            AftersaleFlow flow,
            AftersaleApplications apps,
            OrderFactsService facts,
            ReasonCatalog reasons,
            RecallClaims recalls,
            CsCaseInternalApi cs) {
        this.guard = guard;
        this.s = s;
        this.store = store;
        this.flow = flow;
        this.apps = apps;
        this.facts = facts;
        this.reasons = reasons;
        this.recalls = recalls;
        this.cs = cs;
    }

    // ---------------------------------------------------------------- 支付

    @ApplicationModuleListener
    void on(RefundSucceeded e) {
        if (!RefundBizType.AFTERSALE.name().equals(e.refundBizType()) || store.orders.find(e.bizNo()) == null) {
            return;
        }
        if (guard.firstTime(e.eventId(), "aftersale.refundSucceeded")) {
            flow.refund.onSucceeded(e.bizNo(), e.refundNo(), "OFFLINE".equals(e.method()));
        }
    }

    @ApplicationModuleListener
    void on(RefundFailed e) {
        if (!RefundBizType.AFTERSALE.name().equals(e.refundBizType()) || store.orders.find(e.bizNo()) == null) {
            return;
        }
        if (guard.firstTime(e.eventId(), "aftersale.refundFailed")) {
            flow.refund.onFailed(e.bizNo(), e.refundNo(), e.permanent(), e.failCode());
        }
    }

    @ApplicationModuleListener
    void on(DisputeOpened e) {
        if (guard.firstTime(e.eventId(), "aftersale.disputeOpened")) {
            int n = flow.refund.holdForDispute(e.payNo(), e.disputeNo());
            log.warn("dispute {} on pay {}: {} aftersale orders put on hold", e.disputeNo(), e.payNo(), n);
        }
    }

    @ApplicationModuleListener
    void on(DisputeClosed e) {
        if (guard.firstTime(e.eventId(), "aftersale.disputeClosed")) {
            flow.refund.releaseDispute(e.payNo(), e.disputeNo(), e.outcome());
        }
    }

    // ---------------------------------------------------------------- 交易

    @ApplicationModuleListener
    void on(OrderCancelRequested e) {
        if (!guard.firstTime(e.eventId(), "aftersale.orderCancelRequested")) {
            return;
        }
        CancelRequestReason reason = CancelRequestReason.valueOf(e.reason());
        SystemTrigger trigger = switch (reason) {
            case BUYER_CANCEL_IN_COOLING -> SystemTrigger.BUYER_CANCEL_IN_COOLING;
            case BUYER_CANCEL_REQUEST -> SystemTrigger.BUYER_CANCEL_REQUEST;
            case EARLY_FRAUD_WARNING -> SystemTrigger.EARLY_FRAUD_WARNING;
            case OPS_CANCEL -> null;
        };
        String code = switch (reason) {
            case BUYER_CANCEL_IN_COOLING, BUYER_CANCEL_REQUEST -> "BUYER_CANCEL";
            case EARLY_FRAUD_WARNING -> "EARLY_FRAUD_WARNING";
            case OPS_CANCEL -> "OPS_CANCEL";
        };
        Initiator initiator = reason == CancelRequestReason.OPS_CANCEL ? Initiator.PLATFORM : Initiator.SYSTEM;
        String key = "CANCEL:" + e.orderNo() + ":" + (e.requestNo() == null ? e.eventId() : e.requestNo());
        systemSafe(key, () -> apps.systemUnshipped(e.orderNo(), e.itemIds(), trigger, code, initiator, Actor.SYSTEM));
    }

    @ApplicationModuleListener
    void on(OrderRecallRefundRequired e) {
        if (e.recallNo() != null && guard.firstTime(e.eventId(), "aftersale.recallRefund")) {
            // 召回：逐行登记召回售后资格，未出库的行建系统退款（变更 iteration-5 #69）
            systemSafe("RECALL:" + e.bizNo() + ":" + e.eventId(), () -> recalls.register(e));
            return;
        }
        if (e.recallNo() == null && guard.firstTime(e.eventId(), "aftersale.recallRefund")) {
            // 单纯封禁：未出库的退款，已出库的转客服待办（变更 iteration-5 #181）
            systemSafe("RECALL:" + e.bizNo() + ":" + e.eventId(), () -> recalls.registerBlocked(e));
        }
    }

    // ---------------------------------------------------------------- 履约

    @ApplicationModuleListener
    void on(ShipmentCancelRequired e) {
        if (guard.firstTime(e.eventId(), "aftersale.shipmentCancelRequired")) {
            List<Long> items = e.lines() == null
                    ? List.of()
                    : e.lines().stream().map(LineQuantity::itemId).toList();
            systemSafe(
                    "SHIP_DELAY:" + e.deliveryNo(),
                    () -> apps.systemUnshipped(
                            e.orderNo(),
                            items,
                            SystemTrigger.SHIPMENT_DELAY,
                            "SHIPMENT_DELAY",
                            Initiator.SYSTEM,
                            Actor.SYSTEM));
        }
    }

    /** 自提单到期未取或无法备货（变更 cn-#144）：整单退款；没建出来时货仍在门店且不能再交，转客服待办。 */
    @ApplicationModuleListener
    void on(PickupRefundRequired e) {
        if (!guard.firstTime(e.eventId(), "aftersale.pickupRefundRequired")) {
            return;
        }
        SystemTrigger trigger =
                "EXPIRED".equals(e.reason()) ? SystemTrigger.PICKUP_EXPIRED : SystemTrigger.PICKUP_UNAVAILABLE;
        String no = systemSafe(
                "PICKUP:" + e.deliveryNo() + ":" + e.eventId(),
                () -> apps.systemPickup(e.orderNo(), trigger, java.util.Set.copyOf(e.unsellableItemIds())));
        if (no == null) {
            s.txNew(st -> cs.openSystemCase(new CsCaseInternalApi.OpenSystemCaseCommand(
                    PICKUP_CASE_SOURCE,
                    e.deliveryNo(),
                    e.orderNo(),
                    null,
                    e.buyerId(),
                    e.sellerId(),
                    "Refund review for pickup order " + e.orderNo(),
                    Priority.P2)));
        }
    }

    /** 服务券到期且策略为“过期自动退”：系统建仅退款退未用次数（迭代 5 切片 5A，变更 iteration-5 #6、#16）。 */
    @ApplicationModuleListener
    void on(VoucherExpired e) {
        if (e.autoRefund() && e.unusedUses() > 0 && guard.firstTime(e.eventId(), "aftersale.voucherExpired")) {
            String no = systemSafe(
                    "VOUCHER_EXPIRED:" + e.voucherNo(), () -> apps.systemVoucherExpired(e.orderNo(), e.itemId()));
            if (no == null) {
                voucherExpiryToCase(e);
            }
        }
    }

    /**
     * 过期自动退款没建出来（业务上不成立，或该行正在其他售后单中）：事件已消费不会重投，券的剩余次数没有人退，转客服待办人工处理
     * （幂等键券号；变更 iteration-5 #184）。非业务异常不走这里：监听器回滚后由事件发布登记重投。
     */
    private void voucherExpiryToCase(VoucherExpired e) {
        s.txNew(st -> cs.openSystemCase(new CsCaseInternalApi.OpenSystemCaseCommand(
                VOUCHER_EXPIRY_CASE_SOURCE,
                e.voucherNo(),
                e.orderNo(),
                null,
                e.buyerId(),
                0L, // 事件不带卖家；工单带订单号，坐席由侧栏定位
                "Refund review for expired voucher " + e.voucherNo(),
                Priority.P2)));
    }

    @ApplicationModuleListener
    void on(InterceptResult e) {
        if (store.orders.find(e.aftersaleNo()) == null || !guard.firstTime(e.eventId(), "aftersale.interceptResult")) {
            return;
        }
        Agg a = store.lock(e.aftersaleNo());
        flow.intercepts.applyIntercept(
                a,
                e.lines().stream()
                        .map(l -> new InterceptOutcome(l.itemId(), l.intercepted(), l.success(), l.reason()))
                        .toList());
    }

    @ApplicationModuleListener
    void on(ReturnShipmentScanned e) {
        if (store.orders.find(e.aftersaleNo()) == null || !guard.firstTime(e.eventId(), "aftersale.returnScanned")) {
            return;
        }
        Agg a = store.lock(e.aftersaleNo());
        boolean fast = false;
        if (AftersaleType.RETURN_REFUND.name().equals(a.o.type)
                && (a.status() == AftersaleStatus.WAIT_BUYER_RETURN
                        || a.status() == AftersaleStatus.WAIT_SELLER_RECEIVE)) {
            BuyerRisk risk = apps.risk(a.o.userId);
            Money total = flow.refund
                    .preview(a, null, AftersaleSupport.moneyOrZero(a.o.refundFreightAmount))
                    .refundTotal();
            boolean returnGiftPending = a.gifts.stream()
                    .anyMatch(g -> GiftHandling.RETURN.name().equals(g.handling)
                            && GiftResult.PENDING.name().equals(g.result));
            fast = ReturnPolicyEngine.fastRefund(risk, total, a.o.riskFlag, s.policy(), returnGiftPending);
        }
        flow.returns.onReturnScanned(a, e.scannedAt() == null ? s.now() : e.scannedAt(), fast);
    }

    @ApplicationModuleListener
    void on(ReturnShipmentSigned e) {
        if (store.orders.find(e.aftersaleNo()) == null || !guard.firstTime(e.eventId(), "aftersale.returnSigned")) {
            return;
        }
        Agg a = store.lock(e.aftersaleNo());
        flow.returns.onReturnSigned(a, e.signedAt() == null ? s.now() : e.signedAt(), e.signedZip(), e.riskFlag());
    }

    /** 退货包裹轨迹异常 / 退回发件人（E30，变更 iteration-5 #713）。 */
    @ApplicationModuleListener
    void on(ReturnShipmentException e) {
        if (store.orders.find(e.aftersaleNo()) == null || !guard.firstTime(e.eventId(), "aftersale.returnException")) {
            return;
        }
        flow.returns.onReturnException(
                store.lock(e.aftersaleNo()), e.trackStatus(), e.eventTime() == null ? s.now() : e.eventTime());
    }

    @ApplicationModuleListener
    void on(ReshipDeliveryShipped e) {
        if (store.orders.find(e.aftersaleNo()) == null || !guard.firstTime(e.eventId(), "aftersale.reshipShipped")) {
            return;
        }
        flow.reships.onReshipShipped(store.lock(e.aftersaleNo()), e.deliveryNo());
    }

    /**
     * 退回发件人到仓：建系统仅退款（商品金额与税，原运费不退），按到仓回补；买家已有进行中的单则并入（跳过已锁定的行）。直发包裹（仓为供应商虚拟仓）
     * 的货在供应商处，不回补库存，货款由供应链向供应商索赔（平台 SPI S11，platform-spi #924）。
     */
    @ApplicationModuleListener
    void on(ReturnToSenderReceived e) {
        if (!guard.firstTime(e.eventId(), "aftersale.returnToSender")) {
            return;
        }
        // 地址原因：7 天内可改地址免费重发一次（#382）；同一订单已重发过的、或拒收 / 无人领取，直接退款
        boolean offerRedelivery = "ADDRESS".equals(e.returnReason()) && !redeliveredBefore(e.orderNo());
        Long restockAt = flow.returns.isSupplierWarehouse(e.orderNo(), e.warehouseId()) ? null : e.warehouseId();
        systemSafe(
                "RTS:" + e.packageNo(),
                () -> systemShipped(
                        e.orderNo(),
                        e.lines(),
                        SystemTrigger.RETURN_TO_SENDER,
                        "RETURN_TO_SENDER",
                        restockAt,
                        offerRedelivery ? AftersaleActionPolicy.RTS_CHOICE : null));
    }

    /** 判定丢件：建系统单等买家选择退款或补发（3 天未选默认退款），交易自行写 PACKAGE_LOST 暂停。 */
    @ApplicationModuleListener
    void on(PackageLost e) {
        if (!guard.firstTime(e.eventId(), "aftersale.packageLost")) {
            return;
        }
        systemSafe(
                "LOST:" + e.packageNo(),
                () -> systemShipped(
                        e.orderNo(),
                        e.lines(),
                        SystemTrigger.PACKAGE_LOST,
                        "PACKAGE_LOST",
                        null,
                        AftersaleActionPolicy.LOST_CHOICE));
    }

    @ApplicationModuleListener
    void on(PackageRecovered e) {
        if (!guard.firstTime(e.eventId(), "aftersale.packageRecovered")) {
            return;
        }
        for (OrderRow o : store.orders.listByOrder(e.orderNo())) {
            if (!SystemTrigger.PACKAGE_LOST.name().equals(o.systemTrigger)) {
                continue;
            }
            Agg a = store.lock(o.aftersaleNo);
            if (a.status() == AftersaleStatus.WAIT_SELLER_AUDIT) {
                flow.closer.close(
                        a,
                        "PACKAGE_RECOVERED",
                        Actor.SYSTEM,
                        com.yuanyuan.aftersale.api.AftersaleAction.CLOSE,
                        "Package was found");
            } else if (a.status() != AftersaleStatus.CLOSED) {
                flow.closer.openCase(a, "PACKAGE_RECOVERED", "Lost package was found after resolution", Priority.P2);
            }
        }
    }

    @ApplicationModuleListener
    void on(PackageReturnedToSender e) {
        // 只记录，等仓库扫到退回包裹（ReturnToSenderReceived）再建系统单；通知由通知模块订阅同一事件
        log.info("package {} of order {} returning to sender", e.packageNo(), e.orderNo());
    }

    /** 商家配送迟发：写免审资格（买家对该子单申请仅退款免审）。 */
    @ApplicationModuleListener
    void on(ShipmentDelayed e) {
        if (e.deliveryBy() == DeliveryBy.SELLER && guard.firstTime(e.eventId(), "aftersale.shipmentDelayed")) {
            store.misc.grantFastTrack(e.orderNo(), "SELLER_OVERDUE", e.eventId(), s.nowUtc());
        }
    }

    @ApplicationModuleListener
    void on(TrackingNotActivated e) {
        if ("SUSPECTED_FAKE".equals(e.stage()) && guard.firstTime(e.eventId(), "aftersale.trackingNotActivated")) {
            store.misc.grantFastTrack(e.orderNo(), "SUSPECTED_FAKE", e.eventId(), s.nowUtc());
        }
    }

    @ApplicationModuleListener
    void on(OrderShipped e) {
        if (guard.firstTime(e.eventId(), "aftersale.orderShipped")) {
            store.misc.revokeFastTrack(e.orderNo(), "SELLER_OVERDUE", s.nowUtc());
        }
    }

    @ApplicationModuleListener
    void on(ShipmentPickedUp e) {
        if (guard.firstTime(e.eventId(), "aftersale.shipmentPickedUp")) {
            store.misc.revokeFastTrack(e.orderNo(), "SUSPECTED_FAKE", s.nowUtc());
        }
    }

    // ---------------------------------------------------------------- 系统建单

    /** 同一订单已有退回发件人转重发的售后单：免费重发只给一次。 */
    private boolean redeliveredBefore(String orderNo) {
        return store.orders.listByOrder(orderNo).stream()
                .anyMatch(o -> SystemTrigger.RETURN_TO_SENDER.name().equals(o.systemTrigger)
                        && AftersaleType.RESHIP.name().equals(o.type));
    }

    /**
     * 已发货行的系统单：choiceNode 为空直接退款（退回发件人非地址原因）；否则停在 WAIT_SELLER_AUDIT / choiceNode 等买家选择
     * （LOST_CHOICE 丢件 3 天、RTS_CHOICE 退回发件人地址原因 7 天，超时按 aftersale_timeout_config 自动退款）。
     */
    private String systemShipped(
            String orderNo,
            List<LineQuantity> lq,
            SystemTrigger trigger,
            String reasonCode,
            Long warehouse,
            String choiceNode) {
        OrderContext ctx = facts.load(orderNo, "", false);
        List<LineSpec> lines = new ArrayList<>();
        for (LineQuantity l : lq) {
            if (store.lines.itemLockOwner(l.itemId()) != null) {
                log.info("order {} item {} already in an open aftersale, merged", orderNo, l.itemId());
                continue;
            }
            var lf = ctx.line(l.itemId());
            var q = l.quantity().compareTo(lf.remainingQty()) > 0 ? lf.remainingQty() : l.quantity();
            if (q.isPositive()) {
                lines.add(new LineSpec(l.itemId(), q, null));
            }
        }
        if (lines.isEmpty()) {
            return null;
        }
        Agg a = flow.create(new CreateSpec(
                ctx,
                AftersaleType.REFUND_ONLY_SHIPPED,
                Initiator.SYSTEM,
                trigger,
                reasons.require(reasonCode),
                null,
                List.of(),
                lines,
                List.of(),
                false,
                true,
                Actor.SYSTEM,
                null,
                warehouse));
        if (choiceNode == null) {
            flow.approve(
                    a,
                    null,
                    Money.zero(SiteContext.currency()),
                    null,
                    null,
                    false,
                    false,
                    Actor.SYSTEM,
                    trigger.name());
        } else {
            Instant d = flow.timeouts.deadline(a.o.type, AftersaleStatus.WAIT_SELLER_AUDIT.name(), choiceNode, s.now());
            store.touchNode(a, choiceNode, d);
            s.publisher.publishEvent(new AftersaleChoiceRequired(
                    DomainEvent.newEventId(),
                    a.no(),
                    s.now(),
                    a.no(),
                    a.o.orderNo,
                    a.o.userId,
                    choiceNode,
                    d,
                    a.o.bizCode));
        }
        return a.no();
    }

    // ---------------------------------------------------------------- 上门服务（迭代 6 切片 6A）

    /** 工单 FAILED（买家第二次爽约、现场不具备条件、无产能）：建联动售后单全额退服务费；商品不受影响。 */
    @ApplicationModuleListener
    void on(WorkOrderFailed e) {
        if (!guard.firstTime(e.eventId(), "aftersale.workOrderFailed")) {
            return;
        }
        systemSafe(
                "WO_FAILED:" + e.bizNo(),
                () -> apps.systemService(e.orderNo(), e.itemId(), SystemTrigger.WORK_ORDER_FAILED));
    }

    /** 60 天未预约取消、合并上门的主工单被取消：退服务费。售后自己取消的工单（AFTERSALE_REFUND 等）已在售后单内，不重复。 */
    @ApplicationModuleListener
    void on(WorkOrderCancelled e) {
        if (!guard.firstTime(e.eventId(), "aftersale.workOrderCancelled")) {
            return;
        }
        if ("SCHEDULE_EXPIRED".equals(e.cancelReason()) || "COMBINED_CANCELLED".equals(e.cancelReason())) {
            systemSafe(
                    "WO_CANCELLED:" + e.bizNo(),
                    () -> apps.systemService(
                            e.orderNo(),
                            e.itemId(),
                            "SCHEDULE_EXPIRED".equals(e.cancelReason())
                                    ? SystemTrigger.SCHEDULE_EXPIRED
                                    : SystemTrigger.LINKED_SERVICE));
        }
    }

    /** 主商品退款成功：为服务子行建联动售后单并取消工单。 */
    @ApplicationModuleListener
    void on(com.yuanyuan.events.aftersale.AftersaleRefunded e) {
        if (!guard.firstTime(e.eventId(), "aftersale.serviceLinked")) {
            return;
        }
        Map<Long, com.yuanyuan.common.Quantity> goods = new HashMap<>();
        e.items().stream().filter(i -> "GOODS".equals(i.itemType())).forEach(i -> goods.put(i.itemId(), i.quantity()));
        if (goods.isEmpty()) {
            return;
        }
        systemSafe("WO_LINKED:" + e.bizNo(), () -> {
            apps.linkedAfterMainRefund(e.bizNo(), e.orderNo(), goods);
            return null;
        });
    }

    /** @return 建出的售后单号；没有建单（无可退、业务上不成立）为空 */
    private String systemSafe(String key, java.util.function.Supplier<String> action) {
        try {
            // 独立事务：业务上不成立时只回滚建单，事件消费记录照常提交（不无限重试）
            String no = s.txNew(st -> apps.idempotent(key, () -> {
                String created = action.get();
                return created == null ? "-" : created;
            }));
            return "-".equals(no) ? null : no;
        } catch (BizException e) {
            if (FulfillmentError.FUL_DELIVERY_NOT_READY.code().equals(e.code())) {
                // 已付款、发货单还没生成（履约异步建单）：不能当作拦截失败。抛出让本次消费回滚（含去重登记），
                // 事件发布登记由 worker 补投（EventPublicationMaintenanceJob，缺省 5 分钟后），那时发货单已在，正常拦截退款
                log.warn("system aftersale {} deferred: deliveries not created yet, event will be resubmitted", key);
                throw e;
            }
            log.error("system aftersale {} not created: {} {}", key, e.code(), e.getMessage());
            return null;
        }
    }
}
