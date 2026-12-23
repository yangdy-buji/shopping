package com.yuanyuan.supply.application;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.supply.PurchaseOrderAccepted;
import com.yuanyuan.events.supply.PurchaseOrderFailed;
import com.yuanyuan.events.supply.SupplierCostIncurred;
import com.yuanyuan.spi.supply.CostBreakdown;
import com.yuanyuan.spi.supply.FulfillmentMode;
import com.yuanyuan.spi.supply.LineCost;
import com.yuanyuan.spi.supply.RejectReasonCode;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.supply.domain.PurchaseOrderStatus;
import com.yuanyuan.supply.domain.PurchaseOrderTransitions;
import com.yuanyuan.supply.domain.SourceRouter;
import com.yuanyuan.supply.domain.SourceRouter.Candidate;
import com.yuanyuan.supply.domain.SourceRouter.DemandLine;
import com.yuanyuan.supply.domain.SourceRouter.Route;
import com.yuanyuan.supply.domain.SourceRouter.RoutedLine;
import com.yuanyuan.supply.infrastructure.CatalogRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderCallRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.LineRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoUpdate;
import com.yuanyuan.supply.infrastructure.SupplierOrderRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository.ConnectionRow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 采购单的状态写回、路由建单与换源、受理与失败事件（都在调用方事务里执行）。状态迁移一律先查 {@link PurchaseOrderTransitions}，
 * 再条件更新 {@code WHERE status = ? AND version = ?}；影响 0 行视为并发冲突，返回 false 由调用方放弃本轮。
 */
@Component
public class PurchaseOrderWriter {

    private static final Logger log = LoggerFactory.getLogger(PurchaseOrderWriter.class);

    /** 可以换源的拒单原因。 */
    static final Set<String> SWITCHABLE = Set.of(
            RejectReasonCode.OUT_OF_STOCK.name(),
            RejectReasonCode.PRODUCT_DELISTED.name(),
            RejectReasonCode.PRICE_CHANGED.name(),
            "ACCOUNT_SUSPENDED");

    private final PurchaseOrderRepository pos;
    private final SupplierOrderRepository supplierOrders;
    private final PurchaseOrderCallRepository poCalls;
    private final CatalogRepository catalog;
    private final SupplierRepository suppliers;
    private final SupplySettings settings;
    private final SupplyExceptions exceptions;
    private final ApplicationEventPublisher events;
    private final IdGenerator ids;
    private final Clock clock;

    public PurchaseOrderWriter(
            PurchaseOrderRepository pos,
            SupplierOrderRepository supplierOrders,
            PurchaseOrderCallRepository poCalls,
            CatalogRepository catalog,
            SupplierRepository suppliers,
            SupplySettings settings,
            SupplyExceptions exceptions,
            ApplicationEventPublisher events,
            IdGenerator ids,
            Clock clock) {
        this.pos = pos;
        this.supplierOrders = supplierOrders;
        this.poCalls = poCalls;
        this.catalog = catalog;
        this.suppliers = suppliers;
        this.settings = settings;
        this.exceptions = exceptions;
        this.events = events;
        this.ids = ids;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 已付判定（iteration-5 #1042）

    /** last_action 的“已付”标记（旧版本只写它；新版本照写，判定以 paid_at 为准）。 */
    static final String PAID = "PAID";

    /**
     * 已向供应商付过款（或付款处理中 / 付款步骤已完成）：以 paid_at 为准，它只写一次、不被后续写回覆盖。兼容迁移后仍在跑的旧版本
     * （只写 last_action = PAID、不写 paid_at），待付款状态下 last_action = PAID 也算已付。
     */
    static boolean paid(String status, String lastAction, Instant paidAt) {
        return paidAt != null
                || (PurchaseOrderStatus.AWAITING_PAYMENT.name().equals(status) && PAID.equals(lastAction));
    }

    static boolean paid(PoRow po) {
        return paid(po.status(), po.lastAction(), po.paidAt());
    }

    // ---------------------------------------------------------------- 写回

    /** 迁移到 to（与当前相同则只写字段）；false = 并发冲突。 */
    public boolean move(PoRow po, PurchaseOrderStatus to, PoUpdate u) {
        PurchaseOrderStatus from = PurchaseOrderStatus.valueOf(po.status());
        if (from != to) {
            PurchaseOrderTransitions.check(from, to);
        }
        PoUpdate withStatus = new PoUpdate(
                to.name(),
                u.adapterState(),
                u.resetAdapterState(),
                u.extOrderId(),
                u.payable(),
                u.actualTotal(),
                u.attemptDelta(),
                u.nextAttemptAt(),
                u.lastAction(),
                u.lastError(),
                u.rejectCode(),
                u.submittedAt(),
                u.acceptedAt(),
                u.shippedAt(),
                u.deliveredAt(),
                u.closedAt(),
                u.paidAt());
        if (pos.update(po.id(), po.status(), po.version(), withStatus, clock.instant()) == 0) {
            log.info("purchase order {} changed concurrently ({} -> {}), skipped", po.poNo(), from, to);
            return false;
        }
        return true;
    }

    /** 沿允许的边依次迁移（如 ACCEPTED → IN_FULFILLMENT → SHIPPED），每一步重新读取；false = 冲突或走不通。 */
    public boolean moveAlong(PoRow po, List<PurchaseOrderStatus> path, PoUpdate last) {
        PoRow cur = po;
        for (int i = 0; i < path.size(); i++) {
            PurchaseOrderStatus to = path.get(i);
            PoUpdate u = i == path.size() - 1 ? last : keepLoop(cur);
            if (!move(cur, to, u)) {
                return false;
            }
            cur = pos.findPo(po.id()).orElseThrow();
        }
        return true;
    }

    /** 只换状态、保持提交循环时间的写回。 */
    static PoUpdate keepLoop(PoRow po) {
        return new PoUpdate(
                null,
                null,
                false,
                null,
                null,
                null,
                null,
                po.nextAttemptAt(),
                null,
                po.lastError(),
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    public void recordCall(PoRow po, String operation, String outcome, String detail) {
        poCalls.insertCall(
                ids.nextId(), po.supplierId(), po.id(), po.poNo(), operation, outcome, detail, clock.instant());
    }

    // ---------------------------------------------------------------- 受理

    /**
     * 受理：迁移到 ACCEPTED，登记供应商订单与行实付，发 {@code PurchaseOrderAccepted} 与 {@code SupplierCostIncurred}。
     *
     * @param state 最新的续传状态，可空
     */
    public boolean accepted(PoRow po, List<SupplierOrderRef> refs, CostBreakdown cost, String state) {
        Instant now = clock.instant();
        Money total = cost.total();
        String primary = refs.isEmpty() ? po.extOrderId() : refs.getFirst().supplierOrderId();
        PoUpdate u = acceptedUpdate(state, primary, total, now);
        if (!move(po, PurchaseOrderStatus.ACCEPTED, u)) {
            return false;
        }
        upsertAcceptedSupplierOrders(po, refs, now);
        List<SupplierCostIncurred.Line> costLines = applyLineCosts(po, cost, total);
        publishAccepted(po, refs, total, costLines, now);
        log.info(
                "purchase order {} accepted by {} (delivery {}), total {}",
                po.poNo(),
                po.providerCode(),
                po.deliveryNo(),
                total);
        return true;
    }

    /** 受理的写回内容：续传状态、主供应商单号、实付总额、last_action = ACCEPTED 与受理时间。 */
    private static PoUpdate acceptedUpdate(String state, String primary, Money total, Instant now) {
        return new PoUpdate(
                null,
                state,
                false,
                primary,
                null,
                total.amount(),
                1,
                null,
                "ACCEPTED",
                null,
                null,
                null,
                now,
                null,
                null,
                null,
                null);
    }

    /** 逐个登记供应商订单（状态 ACCEPTED）。 */
    private void upsertAcceptedSupplierOrders(PoRow po, List<SupplierOrderRef> refs, Instant now) {
        for (SupplierOrderRef r : refs) {
            supplierOrders.upsertSupplierOrder(
                    ids.nextId(),
                    po.supplierId(),
                    po.id(),
                    r.supplierOrderId(),
                    null,
                    "ACCEPTED",
                    null,
                    po.currency(),
                    null,
                    null,
                    now);
        }
    }

    /** 按行分摊实付并写行实付单价，返回成本事件的行（平台单位成本与货款单位成本）。 */
    private List<SupplierCostIncurred.Line> applyLineCosts(PoRow po, CostBreakdown cost, Money total) {
        List<LineRow> lines = pos.lines(po.id());
        Map<Long, Money> lineTotals = allocate(lines, cost);
        Map<Long, Money> goodsTotals = goodsTotals(lines, cost);
        List<SupplierCostIncurred.Line> costLines = new ArrayList<>();
        for (LineRow l : lines) {
            Money lineTotal = lineTotals.get(l.id());
            BigDecimal perSourceUnit = lineTotal.amount().divide(BigDecimal.valueOf(l.qty()), 2, RoundingMode.HALF_UP);
            pos.setActualUnitCost(l.id(), perSourceUnit);
            Money perPlatformUnit = Money.of(
                    lineTotal.amount().divide(BigDecimal.valueOf(l.orderQty()), 2, RoundingMode.HALF_UP),
                    total.currency());
            costLines.add(new SupplierCostIncurred.Line(
                    l.itemId(),
                    l.offerId(),
                    l.orderQty(),
                    perPlatformUnit,
                    goodsUnitCost(goodsTotals.get(l.id()), lineTotal, l.orderQty())));
        }
        return costLines;
    }

    /** 发 PurchaseOrderAccepted 与 SupplierCostIncurred（带供应商付款方式）。 */
    private void publishAccepted(
            PoRow po,
            List<SupplierOrderRef> refs,
            Money total,
            List<SupplierCostIncurred.Line> costLines,
            Instant now) {
        List<String> extIds =
                refs.stream().map(SupplierOrderRef::supplierOrderId).toList();
        events.publishEvent(new PurchaseOrderAccepted(
                DomainEvent.newEventId(),
                po.poNo(),
                now,
                po.poNo(),
                po.deliveryNo(),
                po.orderNo(),
                po.supplierId(),
                po.providerCode(),
                extIds,
                total,
                po.bizCode()));
        events.publishEvent(new SupplierCostIncurred(
                DomainEvent.newEventId(),
                po.poNo(),
                now,
                po.poNo(),
                po.deliveryNo(),
                po.orderNo(),
                po.sellerId(),
                po.supplierId(),
                total,
                costLines,
                suppliers
                        .findSupplier(po.supplierId())
                        .map(SupplierRepository.SupplierRow::paymentMode)
                        .orElse(null),
                po.bizCode()));
    }

    /**
     * 按行分摊实付：有行成本时取行成本（单价 × 货源件数），没有时取预期成本；运费、税与其他按货款比例分摊，最后一行吃尾差，合计等于实付。
     */
    static Map<Long, Money> allocate(List<LineRow> lines, CostBreakdown cost) {
        Money total = cost.total();
        Map<Long, Money> goods = goodsTotals(lines, cost);
        Money goodsSum = Money.zero(total.currency());
        for (LineRow l : lines) {
            goodsSum = goodsSum.plus(goods.get(l.id()));
        }
        Map<Long, Money> out = new HashMap<>();
        Money allocated = Money.zero(total.currency());
        for (int i = 0; i < lines.size(); i++) {
            LineRow l = lines.get(i);
            Money share;
            if (i == lines.size() - 1) {
                share = total.minus(allocated);
            } else if (goodsSum.isZero()) {
                share = total.times(BigDecimal.ONE.divide(BigDecimal.valueOf(lines.size()), 6, RoundingMode.HALF_UP));
            } else {
                share = total.times(goods.get(l.id()).amount().divide(goodsSum.amount(), 6, RoundingMode.HALF_UP));
            }
            out.put(l.id(), share);
            allocated = allocated.plus(share);
        }
        return out;
    }

    /** 各行货款（不含运费、税等）：有行成本取行成本，没有取预期成本。 */
    static Map<Long, Money> goodsTotals(List<LineRow> lines, CostBreakdown cost) {
        Map<String, LineCost> byLineNo = new HashMap<>();
        for (LineCost lc : cost.lines()) {
            byLineNo.putIfAbsent(lc.lineNo(), lc);
        }
        Map<Long, Money> out = new HashMap<>();
        for (LineRow l : lines) {
            LineCost lc = byLineNo.get(l.lineNo());
            out.put(
                    l.id(),
                    lc != null
                            ? lc.unitCost().times(lc.quantity())
                            : Money.of(l.expectedUnitCost(), cost.total().currency())
                                    .times(l.qty()));
        }
        return out;
    }

    /**
     * 平台每件货款（直发退货入平台仓的计价，S11，platform-spi #922）：发给买家的运费不计入存货。不高于该行实付（人工供应商只录总额时货款取预期成本，
     * 可能高于实付），保证冲回不超过已确认的直发成本。
     */
    static Money goodsUnitCost(Money goods, Money lineTotal, int orderQty) {
        Money capped = goods.greaterThan(lineTotal) ? lineTotal : goods;
        return Money.of(
                capped.amount().divide(BigDecimal.valueOf(orderQty), 2, RoundingMode.DOWN), lineTotal.currency());
    }

    // ---------------------------------------------------------------- 拒单与换源

    /**
     * 供应商拒单：当前单迁到 REJECTED（提交中）或 CANCELLED（待付款，付款前取消的边），可换源的原因按 priority 换下一个货源生成新采购单
     * （单号 = 首单号-序号），没有可换的发 {@code PurchaseOrderFailed}。
     *
     * @param excludeSupplier 账号被封等：排除该供应商的全部绑定
     */
    public boolean rejected(PoRow po, String reasonCode, String detail, String state, boolean excludeSupplier) {
        if (paid(po)) {
            return holdPaid(po, reasonCode, detail, state);
        }
        PurchaseOrderStatus from = PurchaseOrderStatus.valueOf(po.status());
        PurchaseOrderStatus to =
                from == PurchaseOrderStatus.SUBMITTING ? PurchaseOrderStatus.REJECTED : PurchaseOrderStatus.CANCELLED;
        Instant now = clock.instant();
        PoUpdate u = new PoUpdate(
                null,
                state,
                false,
                null,
                null,
                null,
                1,
                null,
                "REJECTED",
                detail,
                reasonCode,
                null,
                null,
                null,
                null,
                now,
                null);
        if (!move(po, to, u)) {
            return false;
        }
        log.info("purchase order {} rejected by {}: {}", po.poNo(), po.providerCode(), reasonCode);
        rerouteOrFail(po, reasonCode, excludeSupplier, SWITCHABLE.contains(reasonCode), now);
        return true;
    }

    /**
     * 已付款的采购单被拒、被拦或账号停用（iteration-5 #1042）：不迁移、不自动换源、不发 PurchaseOrderFailed——换源会再下一单再付一次款，
     * 而这笔款要等供应商退款或确认受理。停在当前状态、离开提交循环（last_action = PAID_HOLD），开 PAID_NOT_ACCEPTED 工单；
     * 工单重试只续传 submit、不再付款（提交循环按 paid_at 判定），确认供应商退款后才由运营手动换源。
     */
    boolean holdPaid(PoRow po, String reasonCode, String detail, String state) {
        PoUpdate u = new PoUpdate(
                null,
                state,
                false,
                null,
                null,
                null,
                1,
                null,
                "PAID_HOLD",
                reasonCode + (detail == null ? "" : ": " + detail),
                null,
                null,
                null,
                null,
                null,
                null,
                null);
        if (!move(po, PurchaseOrderStatus.valueOf(po.status()), u)) {
            return false;
        }
        String note = "paid, supplier did not accept (" + reasonCode + "): " + (detail == null ? "" : detail);
        exceptions.open(
                po.supplierId(),
                SupplyExceptions.PAID_NOT_ACCEPTED,
                SupplyExceptions.REF_PO,
                po.poNo(),
                reasonCode,
                (note.length() > 400 ? note.substring(0, 400) : note)
                        + "; confirm acceptance or refund with the supplier before retry or switching source");
        log.warn(
                "purchase order {} already paid, not switching source after {} from {}",
                po.poNo(),
                reasonCode,
                po.providerCode());
        return true;
    }

    /**
     * 人工换源（异常工单 SWITCH_SOURCE）：未受理的采购单沿允许的边作废（待充值经待付款），再排除已用过的绑定为同一发货单路由下一张；
     * 没有可换的发 PurchaseOrderFailed(NO_SOURCE)。
     */
    public boolean switchSource(PoRow po, String note) {
        PurchaseOrderStatus from = PurchaseOrderStatus.valueOf(po.status());
        List<PurchaseOrderStatus> path = switch (from) {
            case PENDING, AWAITING_PAYMENT, NEEDS_ACTION -> List.of(PurchaseOrderStatus.CANCELLED);
            case AWAITING_FUNDS -> List.of(PurchaseOrderStatus.AWAITING_PAYMENT, PurchaseOrderStatus.CANCELLED);
            default ->
                throw new com.yuanyuan.common.BizException(
                        com.yuanyuan.supply.api.SupplyError.SUP_PO_ILLEGAL_TRANSITION);
        };
        if (paid(po)) {
            // 运营确认供应商已退款后才会对已付单换源；新单会再付一次款
            log.warn("purchase order {} already paid, switched to another source by operator", po.poNo());
        }
        Instant now = clock.instant();
        PoUpdate last = new PoUpdate(
                null,
                null,
                false,
                null,
                null,
                null,
                null,
                null,
                "SWITCH",
                note,
                "MANUAL_SWITCH",
                null,
                null,
                null,
                null,
                now,
                null);
        if (!moveAlong(po, path, last)) {
            return false;
        }
        rerouteOrFail(po, "NO_SOURCE", false, true, now);
        return true;
    }

    private void rerouteOrFail(PoRow po, String reasonCode, boolean excludeSupplier, boolean switchable, Instant now) {
        if (switchable) {
            Set<Long> excludedBindings = new HashSet<>(pos.bindingsUsedByDelivery(po.deliveryNo()));
            Set<Long> excludedSuppliers = excludeSupplier ? Set.of(po.supplierId()) : Set.of();
            List<DemandLine> demand = pos.lines(po.id()).stream()
                    .map(l -> new DemandLine(l.itemId(), l.offerId(), l.orderQty()))
                    .toList();
            int nextSeq = pos.allForDelivery(po.deliveryNo()).stream()
                            .mapToInt(PoRow::routeSeq)
                            .max()
                            .orElse(po.routeSeq())
                    + 1;
            Optional<PoRow> next = createRouted(
                    new RouteTemplate(
                            po.deliveryNo(),
                            po.fulfillmentNo(),
                            po.orderNo(),
                            po.sellerId(),
                            po.warehouseId(),
                            po.shipToEnc(),
                            po.shipToState(),
                            po.shipToZip3(),
                            po.addressVersion(),
                            po.promisedShipBy(),
                            po.bizCode(),
                            po.rootPoNo()),
                    demand,
                    nextSeq,
                    excludedBindings,
                    excludedSuppliers);
            if (next.isPresent()) {
                log.info(
                        "purchase order {} switched to {} ({})",
                        po.poNo(),
                        next.get().poNo(),
                        reasonCode);
                return;
            }
        }
        events.publishEvent(new PurchaseOrderFailed(
                DomainEvent.newEventId(),
                po.poNo(),
                now,
                po.poNo(),
                po.deliveryNo(),
                po.orderNo(),
                reasonCode,
                po.bizCode()));
    }

    // ---------------------------------------------------------------- 路由建单

    /** 建采购单所需的发货单信息（与路由无关的部分）。 */
    public record RouteTemplate(
            String deliveryNo,
            String fulfillmentNo,
            String orderNo,
            long sellerId,
            long warehouseId,
            byte[] shipToEnc,
            String shipToState,
            String shipToZip3,
            int addressVersion,
            Instant promisedShipBy,
            String bizCode,
            String rootPoNo) {}

    /**
     * 路由并插入一张 PENDING 采购单（next_attempt_at = 现在）。没有启用连接的供应商视为不可用、排除后重新路由。
     *
     * @return 新单；没有可用货源时为空。（delivery_no, route_seq）已存在时抛 DuplicateKeyException
     */
    public Optional<PoRow> createRouted(
            RouteTemplate t,
            List<DemandLine> demand,
            int routeSeq,
            Set<Long> excludedBindings,
            Set<Long> excludedSuppliers) {
        List<Candidate> candidates =
                catalog
                        .candidates(demand.stream()
                                .map(DemandLine::offerId)
                                .distinct()
                                .toList())
                        .stream()
                        .map(c -> new Candidate(
                                c.bindingId(),
                                c.supplierId(),
                                c.offerId(),
                                c.sourceVariantId(),
                                c.extVariantId(),
                                c.packQty(),
                                c.priority(),
                                c.warehouseId(),
                                c.usable(),
                                Money.of(c.costAmount(), SiteContext.currency())))
                        .toList();
        Set<Long> excluded = new HashSet<>(excludedSuppliers);
        for (int guard = 0; guard < 20; guard++) {
            Optional<Route> route = SourceRouter.route(
                    t.warehouseId(), demand, candidates, excludedBindings, excluded, settings.maxOverrun());
            if (route.isEmpty()) {
                return Optional.empty();
            }
            Optional<ConnectionRow> conn =
                    suppliers.firstActiveConnection(route.get().supplierId());
            if (conn.isEmpty()) {
                excluded.add(route.get().supplierId());
                continue;
            }
            return Optional.of(insert(t, route.get(), conn.get(), routeSeq));
        }
        return Optional.empty();
    }

    /**
     * 按路由结果建一张采购单（PENDING、DROPSHIP_TO_CONSUMER）及其各行：单号沿用 rootPoNo（没有则为 "PO" + id），第 2 条起的路由加 "-序号" 后缀。
     * 预期总额、可接受上限与币种取自路由，attempt 为 0、下次处理时间为当前；行按需求数量、货源数量与货源单位成本写入。
     * 写完按 id 重新读出返回。
     */
    private PoRow insert(RouteTemplate t, Route route, ConnectionRow conn, int routeSeq) {
        Instant now = clock.instant();
        long id = ids.nextId();
        String root = t.rootPoNo() != null ? t.rootPoNo() : "PO" + id;
        String poNo = routeSeq == 1 ? root : root + "-" + routeSeq;
        String provider =
                suppliers.findSupplier(route.supplierId()).orElseThrow().providerCode();
        PoRow row = new PoRow(
                id,
                poNo,
                root,
                t.deliveryNo(),
                routeSeq,
                t.fulfillmentNo(),
                t.orderNo(),
                t.sellerId(),
                route.supplierId(),
                provider,
                conn.connectionId(),
                t.bizCode(),
                t.warehouseId(),
                FulfillmentMode.DROPSHIP_TO_CONSUMER.name(),
                t.shipToEnc(),
                t.shipToState(),
                t.shipToZip3(),
                t.addressVersion(),
                null,
                PurchaseOrderStatus.PENDING.name(),
                route.expectedTotal().amount(),
                route.maxAcceptableTotal().amount(),
                null,
                route.expectedTotal().currency().getCurrencyCode(),
                null,
                null,
                null,
                0,
                now,
                null,
                null,
                null,
                null,
                t.promisedShipBy(),
                null,
                null,
                null,
                null,
                null,
                0,
                now,
                null);
        pos.insertPo(row, now);
        for (RoutedLine l : route.lines()) {
            pos.insertLine(
                    new LineRow(
                            ids.nextId(),
                            route.supplierId(),
                            id,
                            String.valueOf(l.demand().itemId()),
                            l.demand().itemId(),
                            l.demand().offerId(),
                            l.source().bindingId(),
                            l.source().sourceVariantId(),
                            l.source().extVariantId(),
                            l.demand().quantity(),
                            l.sourceQty(),
                            l.source().unitCost().amount(),
                            null,
                            l.source().unitCost().currency().getCurrencyCode()),
                    now);
        }
        log.info(
                "purchase order {} created for delivery {} (supplier {}, provider {}, seq {})",
                poNo,
                t.deliveryNo(),
                route.supplierId(),
                provider,
                routeSeq);
        return pos.findPo(id).orElseThrow();
    }
}
