package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.GiftHandling;
import com.yuanyuan.aftersale.api.GiftResult;
import com.yuanyuan.aftersale.api.InspectResult;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.AftersaleTransitions;
import com.yuanyuan.aftersale.domain.RestockCondition;
import com.yuanyuan.aftersale.domain.ReturnFollowUpRules;
import com.yuanyuan.aftersale.domain.ReturnFollowUpRules.LabelFailure;
import com.yuanyuan.aftersale.domain.TimeoutRules;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.GiftRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.CreateReturnLabelCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReturnLabelView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReturnLineDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.TrackReturnCommand;
import com.yuanyuan.fulfillment.api.LabelFailReason;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockApi.AllocationView;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi.WarehouseView;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 退货（设计“退货物流”“验收”）：退货仓与预付面单、买家自寄、首扫（命中首扫即退立即退款，到仓补验收）、签收（3 个工作日自动验收）、
 * 到仓验收（非原物转客服；按行调低、赠品是否退回、可售 / 残次回补后退款，补发单回补后进入补发中）。从 AftersaleFlow 拆出。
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
    private final ReshipFlow reships;
    private final AftersaleCloser closer;
    private final WarehouseAdminApi warehouses;

    ReturnFlow(
            AftersaleSupport s,
            AftersaleStore store,
            TimeoutConfigs timeouts,
            RefundFlow refund,
            FulfillmentApi fulfillment,
            StockApi stock,
            ReshipFlow reships,
            AftersaleCloser closer,
            WarehouseAdminApi warehouses) {
        this.s = s;
        this.store = store;
        this.timeouts = timeouts;
        this.refund = refund;
        this.fulfillment = fulfillment;
        this.stock = stock;
        this.reships = reships;
        this.closer = closer;
        this.warehouses = warehouses;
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
    void setupReturn(Agg a, ReturnMethod method, Long warehouseId, boolean chargeLabel, OrderContext ctx) {
        OrderRow o = a.o;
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

    /** 本次要买的面单：在第一段短事务内读出，事务外调用履约。 */
    private record LabelRequest(ReturnShipmentRow current, CreateReturnLabelCommand command) {}

    /**
     * 生成预付面单（幂等：已有面单直接返回）；面单费按责任计入从退款扣除的面单费或卖家承担运费。
     *
     * <p>三段（review 跟进 C，变更 iteration-4 #193）：外部面单购买（EasyPost）不在售后单行锁内——
     * ① 短事务锁行、校验、抢占购买占位并组装请求；② 挂起事务后调履约 createReturnLabel（履约按“售后单号#1”幂等：已写包裹直接返回，
     * 渠道层按同一键登记、重试先查上次是否已买到）；
     * ③ 短事务重新锁行回写并释放占位。②期间售后单被关闭或改为买家自寄时，关闭 / 自寄看不到面单而不会作废它，所以③发现不再需要时自行作废。
     *
     * <p>购买占位（变更 iteration-4 #240，原 #198 剩余风险）：return_shipment 每个售后单唯一一行，①用条件更新写入令牌与租约
     * （{@link #LABEL_CLAIM_LEASE_KEY}，默认 5 分钟，远大于履约询价 + 购买的超时），只有抢到的请求进入②；并发的请求直接返回当前行
     * （还没有面单，买家页显示生成中）。②失败释放占位允许重试；进程在②中退出时占位留到租约过期，之后的请求接管，
     * 履约 / 渠道按同一幂等键先查上次是否已买到，不会重复扣费。仍存的极端情况：租约过期时原请求仍在调渠道（超时远小于租约，视为可接受）。
     */
    ReturnShipmentRow ensureLabel(String no) {
        String token = s.no("LC");
        LabelRequest req = s.txNew(st -> claimLabel(store.lock(no), token));
        if (req.command() == null) {
            return req.current();
        }
        long shipmentId = req.current().id;
        ReturnLabelView v;
        try {
            v = s.outsideTx(st -> fulfillment.createReturnLabel(req.command()));
        } catch (RuntimeException e) {
            releaseClaim(no, shipmentId, token);
            recordLabelFailure(no, e);
            throw e;
        }
        return s.txNew(st -> {
            ReturnShipmentRow r = writeLabel(store.lock(no), v);
            store.misc.releaseLabelClaim(shipmentId, token);
            store.misc.clearLabelFailure(shipmentId);
            if (r != null) {
                r.labelClaimToken = null;
                r.labelClaimUntil = null;
            }
            return r;
        });
    }

    static final String LABEL_CLAIM_LEASE_KEY = "aftersale.label-claim-lease";
    static final Duration DEFAULT_LABEL_CLAIM_LEASE = Duration.ofMinutes(5);

    /** ①：需要买面单时抢占占位；没抢到（另一请求正在购买）返回空命令。 */
    private LabelRequest claimLabel(Agg a, String token) {
        LabelRequest req = labelRequest(a);
        if (req.command() == null) {
            return req;
        }
        ReturnShipmentRow r = req.current();
        LocalDateTime now = s.nowUtc();
        Duration lease = s.config.getDuration(LABEL_CLAIM_LEASE_KEY, DEFAULT_LABEL_CLAIM_LEASE);
        if (store.misc.claimLabel(r.id, token, now.plus(lease), now) == 0) {
            return new LabelRequest(r, null);
        }
        if (r.labelClaimToken != null) {
            // 上一个占位租约已过期（进程在购买中退出）：接管，履约 / 渠道按幂等键先查是否已买到
            log.warn("aftersale {} return label claim expired, taking over", a.no());
        }
        r.labelClaimToken = token;
        r.labelClaimUntil = now.plus(lease);
        return req;
    }

    static final String LABEL_FAILED_CASE = "RETURN_LABEL_FAILED";

    /** 钱已退出或在途（首扫即退后、或验收后退款中 / 已退款）。 */
    static boolean refundedOrRefunding(Agg a) {
        AftersaleStatus st = a.status();
        return st == AftersaleStatus.REFUNDED || st == AftersaleStatus.REFUNDING;
    }

    /**
     * 面单购买失败（E28，变更 iteration-5 #711）：可重试的（承运商临时错误、渠道不可用、超时）按 5 / 15 分钟退避登记下次重试，
     * 由 aftersale.compensate 扫描 label_retry_at 重买（履约按“售后单号#1”幂等）；不可重试（承运商拒收、地址无效等）或第 3 次仍失败时
     * 标记最终失败（条件更新只成功一次）→ 记买家可见日志“可改为自寄” → 转客服 RETURN_LABEL_FAILED。独立短事务，失败只记日志。
     */
    void recordLabelFailure(String no, RuntimeException e) {
        boolean biz = e instanceof BizException;
        Object detail = biz ? ((BizException) e).details().get("reason") : null;
        String reason = ReturnFollowUpRules.labelFailReason(biz, detail == null ? null : detail.toString());
        LabelFailReason parsed = LabelFailReason.parse(reason);
        boolean retryable = ReturnFollowUpRules.PROVIDER_ERROR.equals(reason) || (parsed != null && parsed.retryable());
        try {
            s.txNew(st -> {
                Agg a = store.lock(no);
                ReturnShipmentRow r = a.shipment;
                if (r == null || labelRequest(a).command() == null) {
                    return null; // 已有面单、已改自寄 / 关闭，或已最终失败
                }
                int count = (r.labelFailCount == null ? 0 : r.labelFailCount) + 1;
                LabelFailure f = ReturnFollowUpRules.afterLabelFailure(count, retryable, s.now());
                LocalDateTime now = s.nowUtc();
                store.misc.recordLabelFailure(
                        r.id, reason, f.retryAt() == null ? null : AftersaleSupport.utc(f.retryAt()), now);
                log.warn(
                        "aftersale {} return label failed ({}), attempt {}, retry at {}",
                        no,
                        reason,
                        count,
                        f.retryAt());
                if (f.giveUp() && store.misc.markLabelFailed(r.id, now) == 1) {
                    store.log(
                            no,
                            Actor.SYSTEM,
                            AftersaleAction.RETURN_LABEL_FAILED,
                            null,
                            null,
                            "We couldn't create a prepaid return label. You can ship the item yourself and add the"
                                    + " tracking number. Our support team has been notified.",
                            null,
                            true);
                    closer.openCase(a, LABEL_FAILED_CASE, ReturnFollowUpRules.labelFailedSubject(reason), Priority.P2);
                }
                return null;
            });
        } catch (RuntimeException x) {
            log.error("aftersale {} record return label failure failed: {}", no, x.toString());
        }
    }

    /** 补偿任务：到期的面单重试（E28）。返回重试成功的单数。 */
    int retryDueLabels(int limit) {
        int n = 0;
        for (String no : store.misc.dueLabelRetries(s.nowUtc(), limit)) {
            com.yuanyuan.common.job.JobRound.item();
            try {
                ReturnShipmentRow r = ensureLabel(no);
                if (r != null && r.labelUrl != null) {
                    n++;
                } else if (r != null && r.id != null) {
                    // 没有买（已改自寄 / 关闭 / 另一请求正在买）：清掉重试时间，另一请求失败时会重新登记
                    store.misc.clearLabelRetry(r.id);
                }
            } catch (RuntimeException e) {
                // 失败已在 ensureLabel 内登记下次重试或转客服
                log.info("aftersale {} return label retry failed: {}", no, e.toString());
            }
        }
        return n;
    }

    private void releaseClaim(String no, long shipmentId, String token) {
        try {
            s.txNew(st -> store.misc.releaseLabelClaim(shipmentId, token));
        } catch (RuntimeException e) {
            // 释放失败只是要等租约过期才能重试，不掩盖购买失败本身
            log.error("aftersale {} release return label claim failed: {}", no, e.toString());
        }
    }

    /** ③：回写面单与面单费；并发的另一次已回写时原样返回，购买期间不再需要时作废刚买的面单。 */
    private ReturnShipmentRow writeLabel(Agg a, ReturnLabelView v) {
        String no = a.no();
        ReturnShipmentRow r = a.shipment;
        if (r == null || r.labelUrl != null) {
            return r; // 另一次（占位被接管后）已回写
        }
        if (labelRequest(a).command() == null) {
            // 购买期间状态已变（关闭 / 自寄 / 已作废）：作废刚买的面单（履约登记，提交后调渠道）
            fulfillment.voidReturnLabel(no);
            if (!Boolean.TRUE.equals(r.labelVoided)) {
                r.labelVoided = true;
                r.updatedAt = s.nowUtc();
                store.misc.updateShipment(r);
                r.version++;
            }
            return r;
        }
        boolean charge = Boolean.TRUE.equals(r.chargeBuyer);
        r.packageNo = v.packageNo();
        r.carrierCode = v.carrierCode();
        r.trackingNo = v.trackingNo();
        r.labelUrl = v.labelUrl();
        r.qrCodeUrl = v.qrCodeUrl();
        r.labelFee = v.fee() == null ? BigDecimal.ZERO : v.fee().amount();
        r.labelExpiresAt = AftersaleSupport.utc(v.expiresAt());
        r.updatedAt = s.nowUtc();
        store.misc.updateShipment(r);
        r.version++;
        if (charge) {
            a.o.returnLabelFee = r.labelFee;
        } else {
            a.o.sellerBorneFreight = AftersaleSupport.moneyOrZero(a.o.sellerBorneFreight)
                    .plus(Money.of(r.labelFee, SiteContext.currency()))
                    .amount();
        }
        store.save(a.o);
        return r;
    }

    /** 是否需要买面单：已有、已作废、不在待买家退货或不是预付面单 / 二维码方式时 command 为空。 */
    private LabelRequest labelRequest(Agg a) {
        ReturnShipmentRow r = a.shipment;
        if (r == null || r.labelUrl != null || Boolean.TRUE.equals(r.labelVoided) || r.labelFailedAt != null) {
            // 已最终失败（变更 iteration-5 #711）：不再自动购买，客服处理或买家改自寄
            return new LabelRequest(r, null);
        }
        ReturnMethod m = ReturnMethod.valueOf(r.method);
        boolean waiting = a.status() == AftersaleStatus.WAIT_BUYER_RETURN;
        if (!waiting || (m != ReturnMethod.PREPAID_LABEL && m != ReturnMethod.QR_CODE)) {
            return new LabelRequest(r, null);
        }
        List<ReturnLineDto> lines = a.items.stream()
                .filter(i -> i.quantity.signum() > 0)
                .map(i -> new ReturnLineDto(i.itemId, new Quantity(i.quantity)))
                .toList();
        return new LabelRequest(
                r,
                new CreateReturnLabelCommand(
                        a.no(), a.o.orderNo, a.o.returnWarehouseId, lines, Boolean.TRUE.equals(r.chargeBuyer)));
    }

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
        s.afterCommit(
                "track return " + no,
                () -> fulfillment.trackReturn(new TrackReturnCommand(no, carrier, tracking, bizCode)));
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

    /**
     * 到仓验收：MISMATCH → 已拒绝并转客服（首扫已退的由客服追回）；其余按行调低金额、确认赠品是否退回、标记回补（可售 / 残次）后退款，
     * 补发单回补原件后进入补发中。首扫即退的单在退款中或已退款时补验收，只记录结果与回补。
     */
    void inspect(Agg a, InspectInput in) {
        OrderRow o = a.o;
        ReturnShipmentRow r = a.shipment;
        boolean waiting = a.status() == AftersaleStatus.WAIT_SELLER_RECEIVE;
        boolean postRefund = Boolean.TRUE.equals(o.refundOnScan)
                && (a.status() == AftersaleStatus.REFUNDING || a.status() == AftersaleStatus.REFUNDED)
                && r != null
                && r.inspectResult == null;
        if (!waiting && !postRefund) {
            throw new BizException(AftersaleError.AFTERSALE_STATE_INVALID);
        }
        if (in.result() == null) {
            throw new BizException(
                    AftersaleError.AFTERSALE_STATE_INVALID,
                    MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "resultRequired"));
        }
        if (r == null) {
            r = new ReturnShipmentRow();
            r.id = s.id();
            r.aftersaleNo = o.aftersaleNo;
            r.method = o.returnMethod == null ? ReturnMethod.BUYER_SELF.name() : o.returnMethod;
            r.currency = SiteContext.currencyCode();
            r.chargeBuyer = false;
            r.createdAt = s.nowUtc();
            r.updatedAt = r.createdAt;
            store.misc.insertShipment(r);
            r.version = 0;
            r.labelVoided = false;
            a.shipment = r;
        }
        r.inspectResult = in.result().name();
        r.inspectRemark = in.remark() == null ? null : AftersaleStore.truncate(in.remark(), 1000);
        r.inspectorId = in.actor().id();
        r.inspectedAt = s.nowUtc();
        if (r.signedAt == null) {
            r.signedAt = r.inspectedAt;
        }
        r.updatedAt = s.nowUtc();
        store.misc.updateShipment(r);
        r.version++;
        long logId = store.logId(
                o.aftersaleNo,
                in.actor(),
                AftersaleAction.INSPECT,
                in.result() + (in.remark() == null ? "" : ": " + in.remark()),
                null,
                true);
        if (in.evidenceKeys() != null) {
            for (String k : in.evidenceKeys()) {
                store.addEvidence(o.aftersaleNo, logId, in.actor(), k);
            }
        }

        if (in.result() == InspectResult.MISMATCH) {
            if (waiting) {
                Instant d = timeouts.deadline(o.type, AftersaleStatus.REJECTED.name(), TimeoutRules.ANY, s.now());
                store.move(
                        a,
                        AftersaleStatus.REJECTED,
                        null,
                        d,
                        in.actor(),
                        AftersaleAction.REJECT,
                        "Returned item doesn't match",
                        InspectResult.MISMATCH.name());
            } else {
                s.publisher.publishEvent(store.statusChanged(a, o.status, InspectResult.MISMATCH.name()));
            }
            closer.openCase(
                    a,
                    "AFTERSALE_TRANSFER",
                    postRefund ? "Mismatch after refund, recover funds" : "Return mismatch",
                    postRefund ? Priority.P1 : Priority.P2);
            return;
        }

        // 赠品
        for (GiftRow g : a.gifts) {
            if (!GiftResult.PENDING.name().equals(g.result)) {
                continue;
            }
            boolean returned = GiftHandling.RETURN.name().equals(g.handling)
                    && in.giftReturned() != null
                    && Boolean.TRUE.equals(in.giftReturned().get(g.giftItemId));
            if (postRefund) {
                // 已退款：不能再扣，只记结果
                g.result = returned ? GiftResult.RETURNED.name() : GiftResult.DEDUCTED.name();
            } else if (returned) {
                g.result = GiftResult.RETURNED.name();
            } else {
                g.handling = GiftHandling.KEEP_DEDUCT.name();
            }
            store.lines.updateGift(g.id, g.handling, g.result, s.nowUtc());
            if (!returned) {
                store.log(
                        o.aftersaleNo,
                        in.actor(),
                        AftersaleAction.GIFT_DEDUCTED,
                        null,
                        null,
                        "Gift " + g.giftItemId + " not returned",
                        Money.of(g.deductValue, SiteContext.currency()),
                        true);
            }
        }
        // 回补标记与调低金额
        Set<Long> resellable = in.restockItemIds() == null ? null : new HashSet<>(in.restockItemIds());
        for (ItemRow it : a.items) {
            boolean giftKept = false;
            for (GiftRow g : a.gifts) {
                if (g.giftItemId.equals(it.itemId)
                        && !GiftHandling.RETURN.name().equals(g.handling)) {
                    giftKept = true;
                }
            }
            if (giftKept) {
                continue;
            }
            boolean sellable =
                    resellable != null ? resellable.contains(it.itemId) : in.result() == InspectResult.RESELLABLE;
            it.restock = true;
            it.restockCondition = (sellable ? RestockCondition.RESELLABLE : RestockCondition.DEFECTIVE).name();
            Money lowered =
                    in.inspectedAmounts() == null ? null : in.inspectedAmounts().get(it.itemId);
            if (lowered != null && !postRefund) {
                Money approved = Money.of(
                        it.approvedAmount != null ? it.approvedAmount : it.applyAmount, SiteContext.currency());
                if (lowered.isNegative() || lowered.greaterThan(approved)) {
                    throw new BizException(
                            AftersaleError.AFTERSALE_AMOUNT_EXCEEDED,
                            MessageText.variant(AftersaleError.AFTERSALE_AMOUNT_EXCEEDED, "item", it.itemId));
                }
                it.inspectedAmount = lowered.amount();
            }
            it.updatedAt = s.nowUtc();
            store.lines.updateItem(it);
        }
        if (postRefund) {
            if (a.status() == AftersaleStatus.REFUNDED) {
                refund.restock(a);
            }
            return;
        }
        if (AftersaleType.RESHIP.name().equals(o.type)) {
            refund.restock(a);
            store.move(
                    a,
                    AftersaleStatus.RESHIPPING,
                    null,
                    null,
                    in.actor(),
                    AftersaleAction.RESHIP_APPROVED,
                    null,
                    in.result().name());
            reships.scheduleReship(o.aftersaleNo);
            return;
        }
        // 验收日志已在上面写过（挂凭证）；进入退款中的迁移并入这一行，时间线不再出现两条“验收”（变更 iteration-5 #770）
        refund.start(a, in.actor(), AftersaleAction.INSPECT, in.result().name(), logId);
    }
}
