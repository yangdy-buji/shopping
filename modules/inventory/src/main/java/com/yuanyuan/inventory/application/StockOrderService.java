package com.yuanyuan.inventory.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockShortageException;
import com.yuanyuan.inventory.domain.AllocationStatus;
import com.yuanyuan.inventory.domain.LineItemType;
import com.yuanyuan.inventory.domain.RuleChainSourcing;
import com.yuanyuan.inventory.domain.StockBizType;
import com.yuanyuan.inventory.domain.StockDelta;
import com.yuanyuan.inventory.infrastructure.InventoryMiscMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationMapper;
import com.yuanyuan.inventory.infrastructure.OrderAllocationRow;
import com.yuanyuan.inventory.infrastructure.StockLogMapper;
import com.yuanyuan.inventory.infrastructure.StockLogRow;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Currency;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private final StockReturns returns;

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
            StockReallocator reallocator,
            StockReturns returns) {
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
        this.returns = returns;
    }

    // ---------------------------------------------------------------- 预占

    /**
     * 下单选仓并锁库存（同一事务）：父单已作废（墓碑）时拒绝；已有分配时按原结果重放（幂等）。规则链选仓后商品缺货抛
     * StockShortageException（赠品缺货不拦，随结果返回），否则按方案锁库存、为每个分配建 LOCKED 行并写选仓日志，
     * 返回分配、是否拆单、低库存与赠品缺货。
     */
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
                        LineItemType.GIFT.is(l.itemType()),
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
                null,
                to == null ? null : to.regionCode(),
                cmd.fixedWarehouseId()));
        RuleChainSourcing.Plan plan = out.plan();
        if (!plan.goodsShortages().isEmpty()) {
            throw new StockShortageException(plan.goodsShortages().stream()
                    .map(StockOrderService::shortage)
                    .toList());
        }
        boolean lowStock = allocs.applyPlan(out, plan.allocations(), StockBizType.LOCK, parent);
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
                    LineItemType.of(l.gift()).name(),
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

    private void validate(SourceAndLockCommand cmd) {
        if (cmd.parentOrderNo() == null
                || cmd.parentOrderNo().isBlank()
                || cmd.lines() == null
                || cmd.lines().isEmpty()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        for (LockLine l : cmd.lines()) {
            if (LineItemType.SERVICE.is(l.itemType())) {
                throw new BizException(InventoryError.INV_SERVICE_NOT_STOCKED);
            }
            if (!LineItemType.GOODS.is(l.itemType()) && !LineItemType.GIFT.is(l.itemType())) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.itemType"));
            }
            requireWholePositive(l.quantity());
        }
        if (cmd.lines().stream().map(LockLine::itemId).distinct().count()
                != cmd.lines().size()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "inventory.duplicateItemId"));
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

    static ShortageLine shortage(RuleChainSourcing.Shortage s) {
        return new ShortageLine(
                s.line().itemId(),
                LineItemType.of(s.line().gift()).name(),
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
        // 锁定发货点（到店自提，cn-#144）不走缓存：门店库存少，缓存里的“有货”会让买家反复提交失败；只查一个仓，代价小
        if (query.fixedWarehouseId() != null) {
            return previewResult(
                    query.lines(),
                    preview(
                            query.sellerId(),
                            query.shipToZip(),
                            query.shipToRegionCode(),
                            query.lines(),
                            null,
                            query.fixedWarehouseId()));
        }
        String key = PreviewCache.key(query);
        PreviewSourcingResult cached = previewCache.get(key);
        if (cached != null) {
            return cached;
        }
        SourcingEngine.Outcome out =
                preview(query.sellerId(), query.shipToZip(), query.shipToRegionCode(), query.lines(), null, null);
        PreviewSourcingResult result = previewResult(query.lines(), out);
        previewCache.put(query, key, result);
        return result;
    }

    @Override
    public void evictPreview(long sellerId, Set<Long> offerIds) {
        // 本实例立即清，再经 Redis pub/sub 广播给其他实例（PreviewCache 订阅，iteration-4 #333）
        previewCache.evict(sellerId, offerIds);
        previewCache.broadcastEvict(sellerId, offerIds);
    }

    /** 预演 / 模拟共用：行号即 itemId，赠品的主商品行为同 offer 的第一个非赠品行。 */
    SourcingEngine.Outcome preview(
            long sellerId, String zip, List<PreviewLine> previewLines, List<RuleChainSourcing.RuleConfig> rules) {
        return preview(sellerId, zip, null, previewLines, rules, null);
    }

    SourcingEngine.Outcome preview(
            long sellerId,
            String zip,
            String regionCode,
            List<PreviewLine> previewLines,
            List<RuleChainSourcing.RuleConfig> rules,
            Long fixedWarehouseId) {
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
                    p.requiredServiceType()));
        }
        return engine.run(
                new SourcingEngine.Input(sellerId, zip, null, lines, false, rules, regionCode, fixedWarehouseId));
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

    /**
     * 发货出库：按 (offer, 仓, 行) 升序逐行加锁（与预占、扣减同序，避免死锁）；按发货单、行、仓幂等。每行从该仓已扣减未出库的分配里
     * 出库（超过剩余报 INV_SHIP_EXCEEDS），按出库成本记流水，再按分配顺序分摊已出库数量，出完的分配记 SHIPPED。
     */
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
                    misc.issueCost(row.offerId, row.warehouseId));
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

    @Override
    @Transactional(readOnly = true)
    public List<ShippedCost> shippedCosts(String deliveryNo) {
        if (deliveryNo == null || deliveryNo.isBlank()) {
            return List.of();
        }
        List<ShippedCost> out = new ArrayList<>();
        for (StockLogRow l : logs.shipLogs(deliveryNo)) {
            BigDecimal qty = l.deltaCommitted.negate();
            out.add(new ShippedCost(
                    l.itemId,
                    l.offerId,
                    l.warehouseId,
                    new Quantity(qty),
                    l.unitCost,
                    l.unitCost == null ? null : costOf(l.unitCost, qty, misc.costCurrency(l.offerId))));
        }
        return out;
    }

    /** 单位成本（4 位）× 数量，按 Money 规则取 2 位（四舍五入）。 */
    static Money costOf(BigDecimal unitCost, BigDecimal qty, String currency) {
        return Money.of(
                unitCost.multiply(qty), Currency.getInstance(currency == null ? SiteContext.currencyCode() : currency));
    }

    // ---------------------------------------------------------------- 回补、补发（实现见 StockReturns）

    @Override
    @Transactional
    public BigDecimal releaseUnshipped(String bizNo, String orderNo) {
        return returns.releaseUnshipped(bizNo, orderNo);
    }

    @Override
    @Transactional
    public void restore(RestoreCommand cmd) {
        returns.restore(cmd);
    }

    @Override
    @Transactional
    public List<AllocationView> deductForReship(ReshipDeductCommand cmd) {
        return returns.deductForReship(cmd);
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
