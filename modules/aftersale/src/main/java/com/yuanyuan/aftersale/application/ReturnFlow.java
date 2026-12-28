package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.InspectResult;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.AftersaleTransitions;
import com.yuanyuan.aftersale.domain.ReturnFollowUpRules;
import com.yuanyuan.aftersale.domain.TimeoutRules;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.TrackReturnCommand;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockApi.AllocationView;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi.WarehouseView;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 退货（设计“退货物流”“验收”）：退货仓与预付面单、买家自寄、首扫（命中首扫即退立即退款，到仓补验收）、签收（3 个工作日自动验收）、
 * 到仓验收（非原物转客服；按行调低、赠品是否退回、可售 / 残次回补后退款，补发单回补后进入补发中）。从 AftersaleFlow 拆出。
 *
 * <p>预付面单在 {@link ReturnLabels}，到仓验收在 {@link ReturnInspection}（iteration-5 #888）；本类保留入口方法。
 */
@Component
class ReturnFlow {

    private static final Logger log = LoggerFactory.getLogger(ReturnFlow.class);

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final TimeoutConfigs timeouts;
    private final RefundFlow refund;
    private final FulfillmentApi fulfillment;
    private final StockApi stock;
    private final AftersaleCloser closer;
    private final WarehouseAdminApi warehouses;
    private final ReturnLabels labels;
    private final ReturnInspection inspection;

    ReturnFlow(
            AftersaleSupport s,
            AftersaleStore store,
            TimeoutConfigs timeouts,
            RefundFlow refund,
            FulfillmentApi fulfillment,
            StockApi stock,
            AftersaleCloser closer,
            WarehouseAdminApi warehouses,
            ReturnLabels labels,
            ReturnInspection inspection) {
        this.s = s;
        this.store = store;
        this.timeouts = timeouts;
        this.refund = refund;
        this.fulfillment = fulfillment;
        this.stock = stock;
        this.closer = closer;
        this.warehouses = warehouses;
        this.labels = labels;
        this.inspection = inspection;
    }

    void moveToWaitReturn(Agg a, Actor actor, String content) {
        Instant deadline =
                timeouts.deadline(a.o.type, AftersaleStatus.WAIT_BUYER_RETURN.name(), TimeoutRules.ANY, s.now());
        store.move(a, AftersaleStatus.WAIT_BUYER_RETURN, null, deadline, actor, AftersaleAction.APPROVE, content);
        if (a.shipment != null) {
            a.shipment.shipBy = AftersaleSupport.utc(deadline);
            a.shipment.updatedAt = s.nowUtc();
            store.misc.updateShipment(a.shipment);
            a.shipment.version++;
        }
        ReturnMethod m = a.o.returnMethod == null ? null : ReturnMethod.valueOf(a.o.returnMethod);
        if (m == ReturnMethod.PREPAID_LABEL || m == ReturnMethod.QR_CODE) {
            String no = a.no();
            s.afterCommit("return label " + no, () -> ensureLabel(no));
        }
    }

    /** 仓库类型 warehouse.type 的供应商虚拟仓取值（库存契约是字符串）。 */
    static final String SUPPLIER_WAREHOUSE = "SUPPLIER";

    /** 该仓是本单分配到的供应商虚拟仓（直发）。 */
    boolean isSupplierWarehouse(String orderNo, long warehouseId) {
        return stock.getAllocations(orderNo).stream()
                .map(AllocationView::warehouse)
                .anyMatch(w -> w.id() == warehouseId && SUPPLIER_WAREHOUSE.equals(w.type()));
    }

    /** 卖家的默认平台仓（启用、不是虚拟仓）；没有时为空（退回原逻辑，库存回补会被库存拒绝并留待人工）。 */
    private WarehouseView platformReturnWarehouse(long sellerId) {
        List<WarehouseView> all = warehouses.listWarehouses(sellerId);
        return all.stream()
                .filter(w -> w.isDefault() && !SUPPLIER_WAREHOUSE.equals(w.type()) && "ACTIVE".equals(w.status()))
                .findFirst()
                .orElse(null);
    }

    /**
     * 退货仓：按原发货仓（一期无单独退货规则，变更 #87）；写地址快照（仓编码、邮编、州）与退货物流行。原发货仓是供应商虚拟仓（直发）时改用卖家的
     * 默认平台仓：直发退货寄回平台自己的退货地址，库存也不能退回虚拟仓（平台 SPI S1-3 / S6-5）。
     */
    void setupReturn(Agg a, ReturnMethod requested, Long warehouseId, boolean chargeLabel, OrderContext ctx) {
        OrderRow o = a.o;
        // 自提订单没有取件地址（客服建单，或买家选了自己寄回而客服按缺省方式同意）：不能让快递员去门店取，改为买家自己寄回（cn-#144）
        ReturnMethod method = ctx.order().pickup() && !labels.collectable(a.no()) ? ReturnMethod.BUYER_SELF : requested;
        Long wid = warehouseId;
        Map<String, Object> address = new LinkedHashMap<>();
        for (AllocationView v : stock.getAllocations(o.orderNo)) {
            if (wid == null || wid == v.warehouse().id()) {
                wid = v.warehouse().id();
                address.put("warehouseId", v.warehouse().id());
                address.put("code", v.warehouse().code());
                address.put("postalCode", v.warehouse().postalCode());
                address.put("state", v.warehouse().state());
                if (SUPPLIER_WAREHOUSE.equals(v.warehouse().type())) {
                    WarehouseView platform = platformReturnWarehouse(o.sellerId);
                    if (platform != null) {
                        wid = platform.id();
                        address.put("warehouseId", platform.id());
                        address.put("code", platform.code());
                        address.put(
                                "postalCode",
                                platform.address() == null
                                        ? null
                                        : platform.address().postalCode());
                        address.put(
                                "state",
                                platform.address() == null
                                        ? null
                                        : platform.address().state());
                    }
                }
                break;
            }
        }
        if (wid == null) {
            throw new BizException(
                    AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                    MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "noReturnWarehouse"));
        }
        o.returnMethod = method.name();
        o.returnWarehouseId = wid;
        o.returnAddressSnapshot = address.isEmpty() ? null : AftersaleSupport.json(address);
        ReturnShipmentRow r = store.misc.shipment(o.aftersaleNo);
        if (r == null) {
            r = new ReturnShipmentRow();
            r.id = s.id();
            r.aftersaleNo = o.aftersaleNo;
            r.method = method.name();
            r.chargeBuyer = chargeLabel;
            r.currency = SiteContext.currencyCode();
            r.createdAt = s.nowUtc();
            r.updatedAt = r.createdAt;
            store.misc.insertShipment(r);
            r.version = 0;
            r.labelVoided = false;
        }
        a.shipment = r;
    }

    /** 见 {@link ReturnLabels#ensureLabel}。 */
    ReturnShipmentRow ensureLabel(String no) {
        return labels.ensureLabel(no);
    }

    /** 钱已退出或在途（首扫即退后、或验收后退款中 / 已退款）。 */
    static boolean refundedOrRefunding(Agg a) {
        AftersaleStatus st = a.status();
        return st == AftersaleStatus.REFUNDED || st == AftersaleStatus.REFUNDING;
    }

    /** 见 {@link ReturnLabels#retryDueLabels}。 */
    int retryDueLabels(int limit) {
        return labels.retryDueLabels(limit);
    }

    // ================================================================ 退货

    // ================================================================ 退货

    /** 买家自寄：填写运单（运费自理）→ 退货在途；作废未使用的预付面单；订阅轨迹。 */
    void submitReturn(Agg a, String carrierCode, String trackingNo, Actor actor) {
        AftersaleTransitions.require(a.status(), AftersaleStatus.WAIT_BUYER_RETURN);
        if (trackingNo == null || trackingNo.isBlank() || carrierCode == null || carrierCode.isBlank()) {
            throw new BizException(AftersaleError.AFTERSALE_TRACKING_INVALID);
        }
        ReturnShipmentRow used = store.misc.shipmentByTracking(carrierCode, trackingNo);
        if (used != null && !used.aftersaleNo.equals(a.no())) {
            throw new BizException(AftersaleError.AFTERSALE_TRACKING_INVALID);
        }
        ReturnShipmentRow r = a.shipment;
        if (r == null) {
            throw new BizException(AftersaleError.AFTERSALE_STATE_INVALID);
        }
        boolean hadLabel = r.labelUrl != null && !Boolean.TRUE.equals(r.labelVoided);
        if (hadLabel) {
            // 只在本事务内登记作废（履约 VoidService），渠道作废在提交后调用，不在售后单行锁内（变更 iteration-4 #193）
            fulfillment.voidReturnLabel(a.no());
            r.labelVoided = true;
            if (Boolean.TRUE.equals(r.chargeBuyer)) {
                a.o.returnLabelFee = BigDecimal.ZERO;
            }
        }
        Instant now = s.now();
        r.method = ReturnMethod.BUYER_SELF.name();
        r.carrierCode = carrierCode.trim();
        r.trackingNo = trackingNo.trim();
        r.shippedAt = AftersaleSupport.utc(now);
        Instant inTransit = timeouts.deadline(a.o.type, AftersaleStatus.WAIT_SELLER_RECEIVE.name(), "IN_TRANSIT", now);
        r.inTransitDeadlineAt = AftersaleSupport.utc(inTransit);
        r.updatedAt = s.nowUtc();
        store.misc.updateShipment(r);
        r.version++;
        a.o.returnMethod = ReturnMethod.BUYER_SELF.name();
        store.move(
                a,
                AftersaleStatus.WAIT_SELLER_RECEIVE,
                "IN_TRANSIT",
                inTransit,
                actor,
                AftersaleAction.SUBMIT_RETURN,
                r.carrierCode + " " + r.trackingNo);
        String no = a.no();
        String carrier = r.carrierCode;
        String tracking = r.trackingNo;
        String bizCode = a.o.bizCode;
        String orderNo = a.o.orderNo;
        s.afterCommit(
                "track return " + no,
                () -> fulfillment.trackReturn(new TrackReturnCommand(no, carrier, tracking, bizCode, orderNo)));
    }

    /**
     * 退货首扫（ReturnShipmentScanned）：待买家退货 → 退货在途；命中首扫即退（风险低、非滥用、无风控标记、金额不超过阈值）立即退款，到仓后补验收。
     *
     * @param fastRefund 由调用方按买家风险预判
     */
    void onReturnScanned(Agg a, Instant scannedAt, boolean fastRefund) {
        ReturnShipmentRow r = a.shipment;
        if (r == null) {
            return;
        }
        if (r.shippedAt == null) {
            r.shippedAt = AftersaleSupport.utc(scannedAt);
        }
        if (a.status() == AftersaleStatus.WAIT_BUYER_RETURN) {
            Instant inTransit =
                    timeouts.deadline(a.o.type, AftersaleStatus.WAIT_SELLER_RECEIVE.name(), "IN_TRANSIT", scannedAt);
            r.inTransitDeadlineAt = AftersaleSupport.utc(inTransit);
            r.updatedAt = s.nowUtc();
            store.misc.updateShipment(r);
            r.version++;
            store.move(
                    a,
                    AftersaleStatus.WAIT_SELLER_RECEIVE,
                    "IN_TRANSIT",
                    inTransit,
                    Actor.SYSTEM,
                    AftersaleAction.RETURN_SCANNED,
                    r.carrierCode + " " + r.trackingNo);
        } else if (a.status() == AftersaleStatus.WAIT_SELLER_RECEIVE) {
            r.updatedAt = s.nowUtc();
            store.misc.updateShipment(r);
            r.version++;
        } else {
            store.warnIllegal("ReturnShipmentScanned", a);
            return;
        }
        if (fastRefund && AftersaleType.RETURN_REFUND.name().equals(a.o.type) && a.o.riskFlag == null) {
            // 首扫即退是附带动作：退不了（争议冻结、可退金额不足等业务拒绝）不能回滚上面的“退货在途”，否则首扫事件永远补投不成功、
            // 售后单停在“待买家退货”直到超时关闭。保存点内执行，失败只撤销退款这部分，到仓验收后照常退款（变更 iteration-5 #827）。
            // 非业务异常（数据库等）照旧整体回滚，由事件补投重试
            try {
                s.nested(() -> {
                    a.o.refundOnScan = true;
                    refund.start(a, Actor.SYSTEM, AftersaleAction.RETURN_SCANNED, "Refund on first carrier scan");
                });
            } catch (BizException e) {
                log.warn("refund on first scan skipped: aftersale={} code={}", a.o.aftersaleNo, e.code());
            }
        }
    }

    /** 退货签收（ReturnShipmentSigned）：记签收与邮编，节点改为“待验收”（3 个工作日自动验收）；有风控标记时关闭自动验收。 */
    void onReturnSigned(Agg a, Instant signedAt, String signedZip, String riskFlag) {
        ReturnShipmentRow r = a.shipment;
        if (r == null) {
            return;
        }
        r.signedAt = AftersaleSupport.utc(signedAt);
        r.signedZip = signedZip;
        if (r.shippedAt == null) {
            r.shippedAt = r.signedAt;
        }
        r.updatedAt = s.nowUtc();
        store.misc.updateShipment(r);
        r.version++;
        if (riskFlag != null) {
            a.o.riskFlag = riskFlag;
        }
        if (a.status() == AftersaleStatus.WAIT_BUYER_RETURN) {
            Instant d = timeouts.deadline(
                    a.o.type, AftersaleStatus.WAIT_SELLER_RECEIVE.name(), TimeoutRules.RECEIVED, signedAt);
            store.move(
                    a,
                    AftersaleStatus.WAIT_SELLER_RECEIVE,
                    TimeoutRules.RECEIVED,
                    d,
                    Actor.SYSTEM,
                    AftersaleAction.RETURN_SIGNED,
                    signedZip);
        } else if (a.status() == AftersaleStatus.WAIT_SELLER_RECEIVE) {
            Instant d = timeouts.deadline(
                    a.o.type, AftersaleStatus.WAIT_SELLER_RECEIVE.name(), TimeoutRules.RECEIVED, signedAt);
            store.touchNode(a, TimeoutRules.RECEIVED, d);
            store.log(a.no(), Actor.SYSTEM, AftersaleAction.RETURN_SIGNED, null, null, signedZip, null, true);
        } else {
            store.save(a.o);
            store.log(a.no(), Actor.SYSTEM, AftersaleAction.RETURN_SIGNED, null, null, signedZip, null, true);
        }
        if (riskFlag != null) {
            store.log(a.no(), Actor.SYSTEM, AftersaleAction.RISK_FLAGGED, null, null, riskFlag, null, false);
        }
    }

    static final String EXCEPTION_CASE = "RETURN_EXCEPTION";

    /**
     * 退货包裹轨迹异常（E30，变更 iteration-5 #713）：记录到 return_shipment 并写买家可见日志；按 {@link ReturnFollowUpRules#onTrackException}
     * 首扫即退已退款的单立即转客服 RETURN_EXCEPTION（钱已退、货可能回不来，客服向承运商查询 / 理赔或联系买家），
     * 未退款的退回发件人转客服联系买家重新寄回，其余只记录、由在途超时（14 天）兜底。转客服只一次（exception_case_at）。
     */
    void onReturnException(Agg a, String trackStatus, Instant at) {
        ReturnShipmentRow r = a.shipment;
        if (r == null) {
            return;
        }
        store.misc.recordTrackException(r.id, trackStatus, AftersaleSupport.utc(at), s.nowUtc());
        boolean rts = "RETURN_TO_SENDER".equals(trackStatus);
        store.log(
                a.no(),
                Actor.SYSTEM,
                AftersaleAction.RETURN_EXCEPTION,
                null,
                null,
                rts
                        ? "The carrier is sending your return package back to you. We'll contact you about next steps."
                        : "The carrier reported a delivery issue with your return package. We're keeping an eye on it.",
                null,
                a.status() != AftersaleStatus.CLOSED);
        boolean refunded = refundedOrRefunding(a);
        if (ReturnFollowUpRules.onTrackException(a.status(), refunded, trackStatus)
                        == ReturnFollowUpRules.ExceptionReaction.OPEN_CASE
                && store.misc.markExceptionCase(r.id, s.nowUtc()) == 1) {
            closer.openCase(
                    a,
                    EXCEPTION_CASE,
                    (refunded ? "Refunded return package " : "Return package ")
                            + (rts ? "returning to sender" : "has a carrier exception"),
                    refunded ? Priority.P1 : Priority.P2);
        }
    }

    /** 验收参数。 */
    record InspectInput(
            InspectResult result,
            String remark,
            List<String> evidenceKeys,
            List<Long> restockItemIds,
            Map<Long, Boolean> giftReturned,
            Map<Long, Money> inspectedAmounts,
            Actor actor) {}

    /** 见 {@link ReturnInspection#inspect}。 */
    void inspect(Agg a, InspectInput in) {
        inspection.inspect(a, in);
    }
}
