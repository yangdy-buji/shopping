package com.yuanyuan.inventory.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockShortageException;
import com.yuanyuan.inventory.domain.AllocationStatus;
import com.yuanyuan.inventory.domain.RuleChainSourcing;
import com.yuanyuan.inventory.domain.StockBizType;
import com.yuanyuan.inventory.domain.StockDelta;
import com.yuanyuan.inventory.infrastructure.InventoryMiscMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationRow;
import com.yuanyuan.inventory.infrastructure.StockLogMapper;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.node.ObjectNode;

/**
 * StockApi 实现。所有写方法与调用方同一事务（REQUIRED）；幂等先查（分配、流水、墓碑），唯一键只做最后防线，
 * 不在方法内吞掉唯一键冲突（异常穿过事务代理会把调用方事务标记为只回滚）。
 * 选仓（sourceAndLock、previewSourcing、deductForReship）走 {@link SourcingEngine} 的规则链；只有一个候选仓时即迭代 1 的单仓行为。
 */
@Service
class StockOrderService implements StockApi {

    static final String SYSTEM = "SYSTEM";
    static final Duration TOMBSTONE_TTL = Duration.ofDays(7);

    private final StockLedger ledger;
    private final Warehouses warehouses;
    private final StockMapper stocks;
    private final StockLogMapper logs;
    private final OrderAllocationMapper allocations;
    private final InventoryMiscMapper misc;
    private final SourcingEngine engine;
    private final PreviewCache previewCache;
    private final Allocations allocs;
    private final SourcingLogWriter logWriter;
    private final StockReallocator reallocator;

    StockOrderService(
            StockLedger ledger,
            Warehouses warehouses,
            StockMapper stocks,
            StockLogMapper logs,
            OrderAllocationMapper allocations,
            InventoryMiscMapper misc,
            SourcingEngine engine,
            PreviewCache previewCache,
            Allocations allocs,
            SourcingLogWriter logWriter,
            StockReallocator reallocator) {
        this.ledger = ledger;
        this.warehouses = warehouses;
        this.stocks = stocks;
        this.logs = logs;
        this.allocations = allocations;
        this.misc = misc;
        this.engine = engine;
        this.previewCache = previewCache;
        this.allocs = allocs;
        this.logWriter = logWriter;
        this.reallocator = reallocator;
    }

    // ---------------------------------------------------------------- 预占

    @Override
    @Transactional
    public SourceAndLockResult sourceAndLock(SourceAndLockCommand cmd) {
        validate(cmd);
        String parent = cmd.parentOrderNo();
        if (misc.activeTombstone(parent, ledger.now()) > 0) {
            throw new BizException(InventoryError.INV_ORDER_ABORTED);
        }
        List<OrderAllocationRow> existing = allocs.byParent(parent);
        if (!existing.isEmpty()) {
            return replay(parent, existing);
        }
        List<RuleChainSourcing.Line> lines = cmd.lines().stream()
                .map(l -> new RuleChainSourcing.Line(
                        l.orderNo(),
                        l.itemId(),
                        "GIFT".equals(l.itemType()),
                        l.parentItemId(),
                        l.offerId(),
                        l.quantity().value(),
                        l.lineAmount() == null ? null : l.lineAmount().amount(),
                        l.requiredCapabilities(),
                        l.requiredServiceCoverage() == null
                                ? null
                                : l.requiredServiceCoverage().serviceType()))
                .toList();
        ShipToDto to = cmd.shipTo();
        SourcingEngine.Outcome out = engine.run(new SourcingEngine.Input(
                cmd.sellerId(),
                to == null ? null : to.postalCode(),
                to == null ? null : to.state(),
                lines,
                true,
                null));
        RuleChainSourcing.Plan plan = out.plan();
        if (!plan.goodsShortages().isEmpty()) {
            throw new StockShortageException(plan.goodsShortages().stream()
                    .map(StockOrderService::shortage)
                    .toList());
        }
        boolean lowStock = lockRows(out, plan.allocations(), StockBizType.LOCK, parent, SYSTEM, null);
        Map<Long, LockLine> byItem = cmd.lines().stream()
                .collect(Collectors.toMap(LockLine::itemId, l -> l, (a, b) -> a, LinkedHashMap::new));
        LocalDateTime now = ledger.now();
        List<OrderAllocationRow> created = new ArrayList<>();
        for (RuleChainSourcing.Allocation al : plan.allocations()) {
            RuleChainSourcing.Line l = al.line();
            OrderAllocationRow a = Allocations.newRow(
                    parent,
                    l.orderNo(),
                    l.itemId(),
                    l.gift() ? "GIFT" : "GOODS",
                    l.parentItemId(),
                    cmd.sellerId(),
                    l.offerId(),
                    byItem.get(l.itemId()).productId(),
                    al.warehouseId(),
                    l.quantity(),
                    AllocationStatus.LOCKED,
                    "",
                    now);
            allocations.insert(a);
            created.add(a);
        }
        List<ShortageLine> giftShortages =
                plan.giftShortages().stream().map(StockOrderService::shortage).toList();
        ObjectNode result = SourcingLogWriter.resultJson(
                "ORDER", created, giftShortages, lowStock, plan.split(), plan.fallbackUsed());
        logWriter.write(parent, cmd.sellerId(), to == null ? null : to.postalCode(), out, plan, result, now);
        Map<Long, WarehouseRow> cache = new HashMap<>(out.warehouses());
        return new SourceAndLockResult(
                parent,
                created.stream().map(a -> allocs.view(a, cache)).toList(),
                plan.split(),
                lowStock,
                plan.onlyGiftShort(),
                giftShortages);
    }

    /**
     * 按 (offer, 仓) 升序汇总条件更新、流水按行记；返回锁后是否有行低于低库存阈值。行已由选仓加锁。
     */
    private boolean lockRows(
            SourcingEngine.Outcome out,
            List<RuleChainSourcing.Allocation> planned,
            StockBizType type,
            String bizNo,
            String operator,
            BigDecimal unitCostOrNull) {
        Map<Allocations.StockKey, List<RuleChainSourcing.Allocation>> groups =
                Allocations.byStockRow(planned, a -> a.line().offerId(), RuleChainSourcing.Allocation::warehouseId);
        boolean lowStock = false;
        for (List<RuleChainSourcing.Allocation> g : groups.values()) {
            StockRow row = out.row(g.getFirst().line().offerId(), g.getFirst().warehouseId());
            ledger.apply(
                    row,
                    type,
                    bizNo,
                    g.stream()
                            .map(a -> new StockLedger.Part(
                                    a.line().itemId(),
                                    type == StockBizType.LOCK
                                            ? StockDelta.lock(a.line().quantity())
                                            : StockDelta.reshipDeduct(a.line().quantity())))
                            .toList(),
                    operator,
                    null,
                    type == StockBizType.RESHIP_DEDUCT ? misc.avgCost(row.offerId) : unitCostOrNull);
            lowStock |= row.levels().isLow(ledger.threshold(row));
        }
        return lowStock;
    }

    private void validate(SourceAndLockCommand cmd) {
        if (cmd.parentOrderNo() == null
                || cmd.parentOrderNo().isBlank()
                || cmd.lines() == null
                || cmd.lines().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        for (LockLine l : cmd.lines()) {
            if ("SERVICE".equals(l.itemType())) {
                throw new BizException(InventoryError.INV_SERVICE_NOT_STOCKED);
            }
            if (!"GOODS".equals(l.itemType()) && !"GIFT".equals(l.itemType())) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "itemType must be GOODS or GIFT.");
            }
            requireWholePositive(l.quantity());
        }
        if (cmd.lines().stream().map(LockLine::itemId).distinct().count()
                != cmd.lines().size()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Duplicate itemId.");
        }
    }

    static void requireWholePositive(Quantity q) {
        if (q == null || !q.isPositive() || !q.isWhole()) {
            throw new BizException(InventoryError.INV_QUANTITY_INVALID);
        }
    }

    /** 幂等重放：分配已存在时按分配与最近一次选仓日志还原结果（lowStock、split、只缺赠品），不再预占。 */
    private SourceAndLockResult replay(String parent, List<OrderAllocationRow> existing) {
        boolean split = existing.stream().map(a -> a.warehouseId).distinct().count() > 1;
        SourcingLogWriter.Replay r = logWriter.replay(parent, split);
        Map<Long, WarehouseRow> cache = warehouses.newCache();
        return new SourceAndLockResult(
                parent,
                existing.stream().map(a -> allocs.view(a, cache)).toList(),
                r.split(),
                r.lowStock(),
                !r.giftShortages().isEmpty(),
                r.giftShortages());
    }

    private static ShortageLine shortage(RuleChainSourcing.Shortage s) {
        return new ShortageLine(
                s.line().itemId(),
                s.line().gift() ? "GIFT" : "GOODS",
                s.line().offerId(),
                new Quantity(s.line().quantity()),
                s.allocatable());
    }

    // ---------------------------------------------------------------- 预演

    @Override
    @Transactional(readOnly = true)
    public PreviewSourcingResult previewSourcing(PreviewSourcingQuery query) {
        if (query.lines() == null || query.lines().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        query.lines().forEach(p -> requireWholePositive(p.quantity()));
        String key = PreviewCache.key(query);
        PreviewSourcingResult cached = previewCache.get(key);
        if (cached != null) {
            return cached;
        }
        SourcingEngine.Outcome out = preview(query.sellerId(), query.shipToZip(), query.lines(), null);
        PreviewSourcingResult result = previewResult(query.lines(), out);
        previewCache.put(key, result);
        return result;
    }

    /** 预演 / 模拟共用：行号即 itemId，赠品的主商品行为同 offer 的第一个非赠品行。 */
    SourcingEngine.Outcome preview(
            long sellerId, String zip, List<PreviewLine> previewLines, List<RuleChainSourcing.RuleConfig> rules) {
        List<RuleChainSourcing.Line> lines = new ArrayList<>();
        for (int i = 0; i < previewLines.size(); i++) {
            PreviewLine p = previewLines.get(i);
            Long parentItem = null;
            if (p.parentOfferId() != null) {
                for (int j = 0; j < previewLines.size(); j++) {
                    PreviewLine q = previewLines.get(j);
                    if (q.parentOfferId() == null && q.offerId() == p.parentOfferId()) {
                        parentItem = (long) j;
                        break;
                    }
                }
            }
            lines.add(new RuleChainSourcing.Line(
                    null,
                    i,
                    p.parentOfferId() != null,
                    parentItem,
                    p.offerId(),
                    p.quantity().value(),
                    null,
                    null,
                    null));
        }
        return engine.run(new SourcingEngine.Input(sellerId, zip, null, lines, false, rules));
    }

    PreviewSourcingResult previewResult(List<PreviewLine> previewLines, SourcingEngine.Outcome out) {
        RuleChainSourcing.Plan plan = out.plan();
        Map<Long, Long> whByItem = new HashMap<>();
        plan.allocations().forEach(a -> whByItem.put(a.line().itemId(), a.warehouseId()));
        List<PreviewAllocation> result = new ArrayList<>();
        boolean lowStock = false;
        for (int i = 0; i < previewLines.size(); i++) {
            Long wh = whByItem.get((long) i);
            result.add(new PreviewAllocation(previewLines.get(i).offerId(), wh, wh != null));
        }
        List<WarehouseBrief> briefs = new ArrayList<>();
        for (Long wh : plan.warehouseIds()) {
            briefs.add(Warehouses.brief(out.warehouses().get(wh)));
        }
        for (RuleChainSourcing.Allocation a : plan.allocations()) {
            StockRow r = out.row(a.line().offerId(), a.warehouseId());
            if (r != null && r.levels().isLow(ledger.threshold(r))) {
                lowStock = true;
            }
        }
        return new PreviewSourcingResult(result, briefs, plan.fulfilled(), plan.split(), lowStock);
    }

    // ---------------------------------------------------------------- 释放

    @Override
    @Transactional
    public void unlock(UnlockCommand cmd) {
        String parent = cmd.parentOrderNo();
        if (parent == null || parent.isBlank()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        List<OrderAllocationRow> all = allocs.byParent(parent);
        boolean whole = cmd.orderNos() == null || cmd.orderNos().isEmpty();
        List<OrderAllocationRow> targets = all.stream()
                .filter(a -> AllocationStatus.LOCKED.name().equals(a.status))
                .filter(a -> whole || cmd.orderNos().contains(a.orderNo))
                .toList();
        release(targets, StockBizType.UNLOCK, parent, cmd.reason());
        if (whole || all.isEmpty()) {
            LocalDateTime now = ledger.now();
            misc.upsertTombstone(
                    parent,
                    SourcingLogWriter.truncate(cmd.reason() == null ? "" : cmd.reason(), 64),
                    now,
                    now.plus(TOMBSTONE_TTL));
        }
    }

    /** LOCKED 分配释放回可售：按 (offer, 仓) 升序加锁与条件更新，流水按行记；数量取未改派走的部分。 */
    private void release(List<OrderAllocationRow> targets, StockBizType type, String bizNo, String reason) {
        Map<Allocations.StockKey, List<OrderAllocationRow>> groups =
                Allocations.byStockRow(targets, a -> a.offerId, a -> a.warehouseId);
        LocalDateTime now = ledger.now();
        for (List<OrderAllocationRow> g : groups.values()) {
            StockRow row = allocs.requireRow(g.getFirst().offerId, g.getFirst().warehouseId);
            ledger.apply(
                    row,
                    type,
                    bizNo,
                    g.stream()
                            .map(a -> new StockLedger.Part(a.itemId, StockDelta.unlock(a.remainingCommitted())))
                            .toList(),
                    SYSTEM,
                    reason,
                    null);
            for (OrderAllocationRow a : g) {
                allocs.transition(
                        a,
                        AllocationStatus.LOCKED,
                        AllocationStatus.RELEASED,
                        a.shippedQuantity,
                        a.releasedQuantity,
                        now);
            }
        }
    }

    @Override
    @Transactional(readOnly = true)
    public LockStatusView getLockByOrder(String parentOrderNo) {
        List<OrderAllocationRow> all = allocs.byParent(parentOrderNo);
        boolean aborted = misc.activeTombstone(parentOrderNo, ledger.now()) > 0;
        String status;
        if (all.isEmpty()) {
            status = aborted ? "RELEASED" : "NONE";
        } else if (all.stream().anyMatch(a -> AllocationStatus.LOCKED.name().equals(a.status))) {
            status = "LOCKED";
        } else if (all.stream()
                .anyMatch(a -> AllocationStatus.DEDUCTED.name().equals(a.status)
                        || AllocationStatus.SHIPPED.name().equals(a.status))) {
            status = "CONFIRMED";
        } else {
            status = "RELEASED";
        }
        Map<Long, WarehouseRow> cache = warehouses.newCache();
        return new LockStatusView(
                parentOrderNo,
                status,
                all.stream().map(a -> allocs.view(a, cache)).toList(),
                aborted);
    }

    // ---------------------------------------------------------------- 扣减、出库

    @Override
    @Transactional
    public void deduct(DeductCommand cmd) {
        List<OrderAllocationRow> all = allocations.selectList(new QueryWrapper<OrderAllocationRow>()
                .eq("order_no", cmd.orderNo())
                .eq("source_biz_no", "")
                .orderByAsc("id"));
        if (all.isEmpty()) {
            throw new BizException(InventoryError.INV_ALLOCATION_NOT_FOUND);
        }
        List<OrderAllocationRow> locked = all.stream()
                .filter(a -> AllocationStatus.LOCKED.name().equals(a.status))
                .toList();
        if (locked.isEmpty()) {
            if (all.stream()
                    .allMatch(a -> AllocationStatus.RELEASED.name().equals(a.status)
                            || AllocationStatus.REALLOCATED.name().equals(a.status))) {
                // 关单释放后迟到的支付：不再扣减，由支付自动退款
                throw new BizException(InventoryError.INV_ALLOCATION_STATE);
            }
            return; // 已扣减：幂等
        }
        Map<Allocations.StockKey, List<OrderAllocationRow>> groups =
                Allocations.byStockRow(locked, a -> a.offerId, a -> a.warehouseId);
        LocalDateTime now = ledger.now();
        for (List<OrderAllocationRow> g : groups.values()) {
            StockRow row = allocs.requireRow(g.getFirst().offerId, g.getFirst().warehouseId);
            ledger.apply(
                    row,
                    StockBizType.DEDUCT,
                    cmd.orderNo(),
                    g.stream()
                            .map(a -> new StockLedger.Part(a.itemId, StockDelta.deduct(a.remainingCommitted())))
                            .toList(),
                    SYSTEM,
                    null,
                    null);
            for (OrderAllocationRow a : g) {
                allocs.transition(
                        a,
                        AllocationStatus.LOCKED,
                        AllocationStatus.DEDUCTED,
                        a.shippedQuantity,
                        a.releasedQuantity,
                        now);
            }
        }
    }

    @Override
    @Transactional
    public void ship(ShipCommand cmd) {
        if (cmd.deliveryNo() == null
                || cmd.deliveryNo().isBlank()
                || cmd.lines() == null
                || cmd.lines().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        // 按 (offer_id, warehouse_id) 升序加行锁，与预占、扣减同一顺序，避免死锁
        Map<Long, Long> offerByItem = new HashMap<>();
        for (OrderAllocationRow a :
                allocations.selectList(new QueryWrapper<OrderAllocationRow>().eq("order_no", cmd.orderNo()))) {
            offerByItem.putIfAbsent(a.itemId, a.offerId);
        }
        List<ShipLine> sorted = new ArrayList<>(cmd.lines());
        sorted.sort(Comparator.comparingLong((ShipLine l) -> offerByItem.getOrDefault(l.itemId(), Long.MAX_VALUE))
                .thenComparingLong(ShipLine::warehouseId)
                .thenComparingLong(ShipLine::itemId));
        LocalDateTime now = ledger.now();
        for (ShipLine line : sorted) {
            requireWholePositive(line.quantity());
            if (logs.exists(StockBizType.SHIP.name(), cmd.deliveryNo(), line.itemId(), line.warehouseId()) > 0) {
                continue; // 幂等：该发货单的该行已出库
            }
            List<OrderAllocationRow> open = allocations
                    .selectList(new QueryWrapper<OrderAllocationRow>()
                            .eq("order_no", cmd.orderNo())
                            .eq("item_id", line.itemId())
                            .eq("warehouse_id", line.warehouseId())
                            .eq("status", AllocationStatus.DEDUCTED.name())
                            .orderByAsc("source_biz_no")
                            .orderByAsc("id"))
                    .stream()
                    .filter(a -> a.remainingCommitted().signum() > 0)
                    .toList();
            if (open.isEmpty()) {
                throw new BizException(InventoryError.INV_ALLOCATION_STATE);
            }
            BigDecimal qty = line.quantity().value();
            BigDecimal remaining =
                    open.stream().map(OrderAllocationRow::remainingCommitted).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (qty.compareTo(remaining) > 0) {
                throw new BizException(InventoryError.INV_SHIP_EXCEEDS);
            }
            StockRow row = allocs.requireRow(open.getFirst().offerId, line.warehouseId());
            ledger.apply(
                    row,
                    StockBizType.SHIP,
                    cmd.deliveryNo(),
                    List.of(new StockLedger.Part(line.itemId(), StockDelta.ship(qty))),
                    SYSTEM,
                    null,
                    misc.avgCost(row.offerId));
            BigDecimal left = qty;
            for (OrderAllocationRow a : open) {
                if (left.signum() == 0) {
                    break;
                }
                BigDecimal take = left.min(a.remainingCommitted());
                left = left.subtract(take);
                BigDecimal shipped = a.shippedQuantity.add(take);
                boolean done = a.quantity
                                .subtract(shipped)
                                .subtract(a.releasedQuantity)
                                .signum()
                        == 0;
                allocs.transition(
                        a,
                        AllocationStatus.DEDUCTED,
                        done ? AllocationStatus.SHIPPED : AllocationStatus.DEDUCTED,
                        shipped,
                        a.releasedQuantity,
                        now);
            }
        }
    }

    // ---------------------------------------------------------------- 回补、补发

    /**
     * 拒付败诉取消子单：释放全部已扣减未出库的数量（committed → available，流水 RESTORE / DISPUTE_LOST）。
     * 按 (offer, 仓) 升序加锁，与预占、扣减、出库同一顺序，避免与并发的库存操作死锁；同一 (item, 仓) 的多条分配
     * （原单与补发）汇总成一条流水——流水唯一键是 (RESTORE, bizNo, itemId, warehouseId)，逐条写会让第二条被幂等检查跳过、
     * committed 永远不释放（全面 review 缺陷）。
     */
    @Override
    @Transactional
    public BigDecimal releaseUnshipped(String bizNo, String orderNo) {
        if (bizNo == null || bizNo.isBlank() || bizNo.length() > 64 || orderNo == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        List<OrderAllocationRow> open = allocations
                .selectList(new QueryWrapper<OrderAllocationRow>()
                        .eq("order_no", orderNo)
                        .eq("status", AllocationStatus.DEDUCTED.name())
                        .orderByAsc("id"))
                .stream()
                .filter(a -> a.remainingCommitted().signum() > 0)
                .filter(a -> logs.exists(StockBizType.RESTORE.name(), bizNo, a.itemId, a.warehouseId) == 0)
                .toList();
        BigDecimal total = BigDecimal.ZERO;
        LocalDateTime now = ledger.now();
        for (List<OrderAllocationRow> g :
                Allocations.byStockRow(open, a -> a.offerId, a -> a.warehouseId).values()) {
            StockRow row = ledger.lock(g.getFirst().offerId, g.getFirst().warehouseId);
            if (row == null) {
                throw new BizException(InventoryError.INV_ALLOCATION_STATE);
            }
            Map<Long, BigDecimal> qtyByItem = new LinkedHashMap<>();
            g.forEach(a -> qtyByItem.merge(a.itemId, a.remainingCommitted(), BigDecimal::add));
            ledger.apply(
                    row,
                    StockBizType.RESTORE,
                    bizNo,
                    qtyByItem.entrySet().stream()
                            .map(e -> new StockLedger.Part(e.getKey(), StockDelta.releaseCommitted(e.getValue(), true)))
                            .toList(),
                    SYSTEM,
                    "DISPUTE_LOST",
                    null);
            for (OrderAllocationRow a : g) {
                BigDecimal qty = a.remainingCommitted();
                AllocationStatus to =
                        a.shippedQuantity.signum() > 0 ? AllocationStatus.SHIPPED : AllocationStatus.RELEASED;
                allocs.transition(
                        a, AllocationStatus.DEDUCTED, to, a.shippedQuantity, a.releasedQuantity.add(qty), now);
                total = total.add(qty);
            }
        }
        return total;
    }

    @Override
    @Transactional
    public void restore(RestoreCommand cmd) {
        requireWholePositive(cmd.quantity());
        StockBizType type = cmd.resellable() ? StockBizType.RESTORE : StockBizType.RESTORE_DEFECTIVE;
        if (logs.exists(type.name(), cmd.aftersaleNo(), cmd.itemId(), cmd.warehouseId()) > 0) {
            return; // 幂等
        }
        List<OrderAllocationRow> all = allocations.selectList(new QueryWrapper<OrderAllocationRow>()
                .eq("order_no", cmd.orderNo())
                .eq("item_id", cmd.itemId())
                .orderByAsc("source_biz_no")
                .orderByAsc("id"));
        if (all.isEmpty()) {
            throw new BizException(InventoryError.INV_ALLOCATION_NOT_FOUND);
        }
        BigDecimal qty = cmd.quantity().value();
        OrderAllocationRow unshipped = all.stream()
                .filter(a -> AllocationStatus.DEDUCTED.name().equals(a.status))
                .filter(a -> a.warehouseId == cmd.warehouseId())
                .filter(a -> a.remainingCommitted().compareTo(qty) >= 0)
                .findFirst()
                .orElse(null);
        if (unshipped == null && all.stream().noneMatch(a -> a.shippedQuantity.signum() > 0)) {
            // 没有出过库的货不能按退货入仓回补（否则凭空增加库存）
            throw new BizException(InventoryError.INV_ALLOCATION_STATE);
        }
        OrderAllocationRow ref = all.getFirst();
        StockRow row = ledger.lock(ref.offerId, cmd.warehouseId());
        if (row == null) {
            // 退货仓没有该 offer 的库存行：先建（seller / product 取自分配）
            warehouses.ofSeller(ref.sellerId, cmd.warehouseId());
            row = ledger.createZeroRow(ref.sellerId, ref.offerId, ref.productId, cmd.warehouseId())
                    .row();
        }
        StockDelta delta = unshipped != null
                ? StockDelta.releaseCommitted(qty, cmd.resellable())
                : StockDelta.returnInbound(qty, cmd.resellable());
        ledger.apply(
                row,
                type,
                cmd.aftersaleNo(),
                List.of(new StockLedger.Part(cmd.itemId(), delta)),
                SYSTEM,
                unshipped != null ? "REFUND_BEFORE_SHIP" : "RETURN_INBOUND",
                null);
        if (unshipped != null) {
            BigDecimal released = unshipped.releasedQuantity.add(qty);
            boolean done = unshipped
                            .quantity
                            .subtract(unshipped.shippedQuantity)
                            .subtract(released)
                            .signum()
                    == 0;
            AllocationStatus to = !done
                    ? AllocationStatus.DEDUCTED
                    : unshipped.shippedQuantity.signum() > 0 ? AllocationStatus.SHIPPED : AllocationStatus.RELEASED;
            allocs.transition(
                    unshipped, AllocationStatus.DEDUCTED, to, unshipped.shippedQuantity, released, ledger.now());
        }
    }

    @Override
    @Transactional
    public List<AllocationView> deductForReship(ReshipDeductCommand cmd) {
        if (cmd.aftersaleNo() == null
                || cmd.aftersaleNo().isBlank()
                || cmd.lines() == null
                || cmd.lines().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        Map<Long, WarehouseRow> cache = warehouses.newCache();
        List<OrderAllocationRow> existing = allocations.selectList(new QueryWrapper<OrderAllocationRow>()
                .eq("source_biz_no", cmd.aftersaleNo())
                .orderByAsc("id"));
        if (!existing.isEmpty()) {
            return existing.stream().map(a -> allocs.view(a, cache)).toList();
        }
        cmd.lines().forEach(l -> requireWholePositive(l.quantity()));
        List<RuleChainSourcing.Line> lines = cmd.lines().stream()
                .map(l -> new RuleChainSourcing.Line(
                        cmd.orderNo(),
                        l.itemId(),
                        false,
                        null,
                        l.offerId(),
                        l.quantity().value(),
                        null,
                        null,
                        null))
                .toList();
        ShipToDto to = cmd.shipTo();
        SourcingEngine.Outcome out = engine.run(new SourcingEngine.Input(
                cmd.sellerId(),
                to == null ? null : to.postalCode(),
                to == null ? null : to.state(),
                lines,
                true,
                null));
        RuleChainSourcing.Plan plan = out.plan();
        if (!plan.goodsShortages().isEmpty()) {
            throw new StockShortageException(plan.goodsShortages().stream()
                    .map(StockOrderService::shortage)
                    .toList());
        }
        lockRows(out, plan.allocations(), StockBizType.RESHIP_DEDUCT, cmd.aftersaleNo(), SYSTEM, null);
        String parent = allocations
                .selectList(new QueryWrapper<OrderAllocationRow>()
                        .eq("order_no", cmd.orderNo())
                        .eq("source_biz_no", "")
                        .last("LIMIT 1"))
                .stream()
                .map(a -> a.parentOrderNo)
                .findFirst()
                .orElse(cmd.orderNo());
        LocalDateTime now = ledger.now();
        cache.putAll(out.warehouses());
        Map<Long, ReshipLine> byItem = new HashMap<>();
        cmd.lines().forEach(l -> byItem.put(l.itemId(), l));
        List<OrderAllocationRow> created = new ArrayList<>();
        for (RuleChainSourcing.Allocation al : plan.allocations()) {
            ReshipLine l = byItem.get(al.line().itemId());
            OrderAllocationRow a = Allocations.newRow(
                    parent,
                    cmd.orderNo(),
                    l.itemId(),
                    "GOODS",
                    null,
                    cmd.sellerId(),
                    l.offerId(),
                    l.productId(),
                    al.warehouseId(),
                    l.quantity().value(),
                    AllocationStatus.DEDUCTED,
                    cmd.aftersaleNo(),
                    now);
            allocations.insert(a);
            created.add(a);
        }
        logWriter.write(
                cmd.aftersaleNo(),
                cmd.sellerId(),
                to == null ? null : to.postalCode(),
                out,
                plan,
                SourcingLogWriter.resultJson("RESHIP", created, List.of(), false, plan.split(), plan.fallbackUsed()),
                now);
        return created.stream().map(a -> allocs.view(a, cache)).toList();
    }

    // ---------------------------------------------------------------- 改派

    @Override
    @Transactional
    public AllocationView reallocate(ReallocateCommand cmd) {
        return reallocator.reallocate(cmd);
    }

    // ---------------------------------------------------------------- 查询

    @Override
    @Transactional(readOnly = true)
    public List<AllocationView> getAllocations(String orderNo) {
        Map<Long, WarehouseRow> cache = warehouses.newCache();
        return allocations
                .selectList(new QueryWrapper<OrderAllocationRow>()
                        .eq("order_no", orderNo)
                        .orderByAsc("id"))
                .stream()
                .map(a -> allocs.view(a, cache))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<LockedByUnpaidView> lockedByUnpaid(List<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return List.of();
        }
        return stocks.totalsByOffer(offerIds).stream()
                .map(t -> new LockedByUnpaidView(t.offerId, t.locked, t.available))
                .toList();
    }
}
